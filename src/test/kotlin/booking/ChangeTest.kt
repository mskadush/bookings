package booking

import booking.models.BookingId
import booking.modules.booking.domain.cancel
import booking.modules.booking.domain.confirm
import booking.modules.booking.domain.finish
import booking.modules.booking.domain.reschedule
import booking.modules.booking.inbound.http.models.ConfirmRequest
import za.skadush.framework.models.ModulithException
import io.ktor.http.HttpStatusCode
import java.time.Clock
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ChangeTest {
    private val db = TestDb.create()

    private fun book(f: Fixture, who: TestCaller, hour: Int, minute: Int = 0) =
        db.confirm(CLOCK, who, ConfirmRequest(f.branchId, f.typeId, f.at(TUESDAY, hour, minute).toString()))

    private fun refused(status: HttpStatusCode, code: String, block: () -> Unit) {
        val e = assertFailsWith<ModulithException> { block() }
        assertEquals(status, e.statusCode)
        assertEquals(code, e.errorCode)
    }

    private fun events(id: BookingId, event: String) =
        db.count("SELECT count(*) FROM outbox WHERE booking_id = ? AND event = ?", id, event)

    @Test
    fun `cancel frees the time, bumps the version and writes mail and audit once`() {
        val f = Fixture(db)
        val who = caller()
        val view = book(f, who, 10)
        val done = db.cancel(who.ctx, view.id, view.version)
        assertEquals("CANCELLED", done.status)
        assertEquals(2, done.version)
        assertEquals(1, events(view.id, "CANCELLED"))
        assertEquals(2, db.count("SELECT count(*) FROM audit WHERE booking_id = ?", view.id))
        assertEquals("CONFIRMED", book(f, caller(1), 10).status)
    }

    @Test
    fun `a stale version fails and changes nothing`() {
        val f = Fixture(db)
        val who = caller()
        val view = book(f, who, 10)
        db.cancel(who.ctx, view.id, view.version)
        refused(HttpStatusCode.Conflict, "stale_version") { db.cancel(who.ctx, view.id, view.version) }
        val other = book(f, caller(2), 11)
        db.reschedule(staff("x"), CLOCK, other.id, other.version, f.at(TUESDAY, 12))
        refused(HttpStatusCode.Conflict, "stale_version") {
            db.reschedule(staff("x"), CLOCK, other.id, other.version, f.at(TUESDAY, 13))
        }
        assertEquals(1, events(view.id, "CANCELLED"))
        assertEquals(0, events(other.id, "CANCELLED"))
    }

    @Test
    fun `a customer cannot touch another customer's booking, staff can`() {
        val f = Fixture(db)
        val view = book(f, caller(), 10)
        refused(HttpStatusCode.Conflict, "booking_not_found") { db.cancel(caller(9).ctx, view.id, view.version) }
        assertEquals("CANCELLED", db.cancel(staff(), view.id, view.version).status)
    }

    @Test
    fun `reschedule moves the booking and mails once`() {
        val f = Fixture(db)
        val who = caller()
        val view = book(f, who, 10)
        val moved = db.reschedule(who.ctx, CLOCK, view.id, view.version, f.at(TUESDAY, 14))
        assertEquals(f.at(TUESDAY, 14).toString(), moved.start)
        assertEquals(f.at(TUESDAY, 14, 30).toString(), moved.end)
        assertEquals(2, moved.version)
        assertEquals(1, events(view.id, "RESCHEDULED"))
        assertEquals("CONFIRMED", book(f, caller(1), 10).status)
    }

    @Test
    fun `reschedule to a taken time is 409 and to a closed time is 422`() {
        val f = Fixture(db)
        f.closure(f.at(TUESDAY, 12), f.at(TUESDAY, 13))
        val view = book(f, caller(), 10)
        book(f, caller(1), 14)
        refused(HttpStatusCode.Conflict, "slot_taken") {
            db.reschedule(staff(), CLOCK, view.id, view.version, f.at(TUESDAY, 14))
        }
        refused(HttpStatusCode.Conflict, "closed") {
            db.reschedule(staff(), CLOCK, view.id, view.version, f.at(TUESDAY, 12))
        }
        assertEquals(0, events(view.id, "RESCHEDULED"))
    }

    @Test
    fun `completed and no-show keep the time, need a past booking and send no mail`() {
        val f = Fixture(db)
        val first = book(f, caller(), 10)
        val second = book(f, caller(1), 11)
        val clerk = staff()
        refused(HttpStatusCode.Conflict, "not_past") { db.finish(clerk, CLOCK, first.id, first.version, "COMPLETED") }
        val later = Clock.fixed(f.at(TUESDAY, 18), ZoneOffset.UTC)
        assertEquals("COMPLETED", db.finish(clerk, later, first.id, first.version, "COMPLETED").status)
        assertEquals("NO_SHOW", db.finish(clerk, later, second.id, second.version, "NO_SHOW").status)
        refused(HttpStatusCode.Conflict, "bad_status") { db.finish(clerk, later, second.id, 3, "CANCELLED") }
        refused(HttpStatusCode.Conflict, "stale_version") { db.finish(clerk, later, first.id, first.version, "NO_SHOW") }
        refused(HttpStatusCode.Conflict, "slot_taken") { book(f, caller(2), 10) }
        assertEquals(0, db.count("SELECT count(*) FROM outbox WHERE booking_id = ? AND event <> 'CONFIRMED'", first.id))
        assertEquals(2, db.count("SELECT count(*) FROM audit WHERE booking_id = ?", first.id))
    }
}
