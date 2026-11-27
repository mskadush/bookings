package booking

import booking.models.AdvisorId
import booking.models.BookingId
import booking.modules.booking.domain.models.ShiftKind
import booking.modules.booking.domain.models.Span
import booking.modules.booking.domain.ReassignService
import booking.modules.booking.inbound.http.models.ConfirmRequest
import booking.modules.booking.outbound.events.BookingEventPublisher
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.LockMode
import booking.modules.booking.outbound.persistence.addClosure
import booking.modules.booking.outbound.persistence.addShift
import booking.modules.booking.outbound.persistence.inBranchTx
import booking.modules.booking.outbound.persistence.setActive
import za.skadush.framework.models.ModulithException
import booking.platform.infrastructure.persistence.columns.tstzrange
import io.ktor.http.HttpStatusCode
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ReassignTest {
    private val db = TestDb.create()
    private val reassigner = ReassignService(CLOCK, BookingEventPublisher())

    private fun BranchTx.reconcile(advisor: AdvisorId? = null, within: Span? = null) =
        reassigner.reconcile(staff(), this, advisor, within)

    private fun book(f: Fixture, hour: Int, n: Int = 0) =
        db.confirm(CLOCK, caller(n), ConfirmRequest(f.branchId, f.typeId, f.at(TUESDAY, hour).toString()))

    private fun outbox(id: BookingId, event: String) =
        db.count("SELECT count(*) FROM outbox WHERE booking_id = ? AND event = ?", id, event)

    private fun status(id: BookingId) = db.read { c ->
        c.query("SELECT status, advisor_id, version, lower(period) FROM booking WHERE id = ?", id) {
            listOf(
                it.getString(1), AdvisorId(it.getObject(2, UUID::class.java)), it.getInt(3),
                it.getTimestamp(4).toInstant(),
            )
        }.single()
    }

    private fun reassign(f: Fixture, advisor: AdvisorId) = db.inBranchTx(f.branchId, LockMode.EXCLUSIVE) {
        reconcile(advisor)
    }

    private fun leave(f: Fixture, advisor: AdvisorId, from: Int, to: Int) =
        db.inBranchTx(f.branchId, LockMode.EXCLUSIVE) {
            val span = Span(f.at(TUESDAY, from), f.at(TUESDAY, to))
            addShift(advisor, span, ShiftKind.LEAVE)
            reconcile(advisor)
        }

    @Test
    fun `an advisor off sick hands the booking to a free colleague, once`() {
        val f = Fixture(db)
        val second = f.advisor()
        val view = book(f, 10)
        assertEquals(f.advisorId, view.advisorId)
        assertEquals(1, leave(f, f.advisorId, 9, 12))
        assertEquals(listOf("CONFIRMED", second, 2), status(view.id).take(3))
        assertEquals(1, outbox(view.id, "ADVISOR_CHANGED"))
        assertEquals(0, reassign(f, f.advisorId))
        assertEquals(1, outbox(view.id, "ADVISOR_CHANGED"))
        assertEquals(2, db.count("SELECT count(*) FROM audit WHERE booking_id = ?", view.id))
    }

    @Test
    fun `a rerun after the job already ran writes no new rows`() {
        val f = Fixture(db)
        val second = f.advisor()
        val view = book(f, 10)
        db.exec(
            "INSERT INTO advisor_shift (advisor_id, period, kind) VALUES (?, tstzrange(?, ?, '[)'), 'LEAVE')",
            f.advisorId, f.at(TUESDAY, 9), f.at(TUESDAY, 12),
        )
        assertEquals(1, reassign(f, f.advisorId))
        assertEquals(0, reassign(f, f.advisorId))
        assertEquals(second, status(view.id)[1])
        assertEquals(2, db.count("SELECT count(*) FROM outbox WHERE booking_id = ?", view.id))
    }

    @Test
    fun `with no one free the booking is cancelled and mailed`() {
        val f = Fixture(db)
        val view = book(f, 10)
        leave(f, f.advisorId, 9, 12)
        assertEquals("CANCELLED", status(view.id)[0])
        assertEquals(1, outbox(view.id, "CANCELLED"))
        val e = assertFailsWith<ModulithException> { db.cancel(staff(), view.id, view.version) }
        assertEquals("stale_version", e.errorCode)
    }

    @Test
    fun `a taken colleague does not get a double booking`() {
        val f = Fixture(db)
        val second = f.advisor()
        val mine = book(f, 10, 0)
        val theirs = book(f, 10, 1)
        assertEquals(setOf(f.advisorId, second), setOf(mine.advisorId, theirs.advisorId))
        val victim = if (mine.advisorId == f.advisorId) mine else theirs
        val kept = if (victim === mine) theirs else mine
        leave(f, f.advisorId, 9, 12)
        assertEquals("CANCELLED", status(victim.id)[0])
        assertEquals(listOf("CONFIRMED", second), status(kept.id).take(2))
    }

    @Test
    fun `a closure moves the booking to the nearest free time, or cancels it`() {
        val f = Fixture(db)
        val moved = book(f, 10)
        db.inBranchTx(f.branchId, LockMode.EXCLUSIVE) {
            val span = Span(f.at(TUESDAY, 10), f.at(TUESDAY, 11))
            addClosure(span, "burst pipe")
            reconcile(within = span)
        }
        val now = status(moved.id)
        assertEquals("CONFIRMED", now[0])
        val start = now[3] as Instant
        assertTrue(start < f.at(TUESDAY, 10) || start >= f.at(TUESDAY, 11), "$start is inside the closure")
        assertEquals(1, outbox(moved.id, "RESCHEDULED"))

        val g = Fixture(db)
        val cancelled = book(g, 10)
        db.inBranchTx(g.branchId, LockMode.EXCLUSIVE) {
            val span = Span(g.at(TUESDAY, 0), g.at(TUESDAY.plusDays(1), 0))
            addClosure(span, "all day")
            reconcile(within = span)
        }
        assertEquals("CANCELLED", status(cancelled.id)[0])
        assertEquals(1, outbox(cancelled.id, "CANCELLED"))
    }

    @Test
    fun `deactivating an advisor reassigns their future bookings`() {
        val f = Fixture(db)
        val second = f.advisor()
        val view = book(f, 10)
        db.inBranchTx(f.branchId, LockMode.EXCLUSIVE) {
            setActive(f.advisorId, false)
            reconcile(f.advisorId)
        }
        assertEquals(second, status(view.id)[1])
        val failure = assertFailsWith<ModulithException> { db.cancel(staff(), view.id, 1) }
        assertEquals(HttpStatusCode.Conflict, failure.statusCode)
    }
}
