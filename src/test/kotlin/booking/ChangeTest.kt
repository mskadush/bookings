package booking

import booking.modules.booking.domain.cancel
import booking.modules.booking.domain.confirm
import booking.modules.booking.domain.finish
import booking.modules.booking.domain.models.Actor
import booking.modules.booking.domain.models.Caller
import booking.modules.booking.domain.reschedule
import booking.modules.booking.inbound.http.models.ConfirmRequest
import booking.platform.infrastructure.auth.caller
import booking.platform.infrastructure.ktor.ApiError
import io.ktor.http.HttpStatusCode
import java.time.Clock
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ChangeTest {
    private val db = TestDb.create()

    private fun book(f: Fixture, who: Caller, hour: Int, minute: Int = 0) =
        db.confirm(CLOCK, who, ConfirmRequest(f.branchId, f.typeId, f.at(TUESDAY, hour, minute).toString()))

    private fun Caller.actor() = Actor("customer:$subject", subject)

    private fun refused(status: HttpStatusCode, code: String, block: () -> Unit) {
        val e = assertFailsWith<ApiError> { block() }
        assertEquals(status, e.status)
        assertEquals(code, e.code)
    }

    private fun events(id: UUID, event: String) =
        db.count("SELECT count(*) FROM outbox WHERE booking_id = ? AND event = ?", id, event)

    @Test
    fun `cancel frees the time, bumps the version and writes mail and audit once`() {
        val f = Fixture(db)
        val who = caller()
        val view = book(f, who, 10)
        val done = db.cancel(view.id, view.version, who.actor())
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
        db.cancel(view.id, view.version, who.actor())
        refused(HttpStatusCode.Conflict, "stale_version") { db.cancel(view.id, view.version, who.actor()) }
        val other = book(f, caller(2), 11)
        db.reschedule(CLOCK, other.id, other.version, f.at(TUESDAY, 12), Actor("staff:x"))
        refused(HttpStatusCode.Conflict, "stale_version") {
            db.reschedule(CLOCK, other.id, other.version, f.at(TUESDAY, 13), Actor("staff:x"))
        }
        assertEquals(1, events(view.id, "CANCELLED"))
        assertEquals(0, events(other.id, "CANCELLED"))
    }

    @Test
    fun `a customer cannot touch another customer's booking, staff can`() {
        val f = Fixture(db)
        val view = book(f, caller(), 10)
        refused(HttpStatusCode.NotFound, "booking_not_found") { db.cancel(view.id, view.version, caller(9).actor()) }
        assertEquals("CANCELLED", db.cancel(view.id, view.version, Actor("staff:s")).status)
    }

    @Test
    fun `reschedule moves the booking and mails once`() {
        val f = Fixture(db)
        val who = caller()
        val view = book(f, who, 10)
        val moved = db.reschedule(CLOCK, view.id, view.version, f.at(TUESDAY, 14), who.actor())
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
            db.reschedule(CLOCK, view.id, view.version, f.at(TUESDAY, 14), Actor("staff:s"))
        }
        refused(HttpStatusCode.UnprocessableEntity, "closed") {
            db.reschedule(CLOCK, view.id, view.version, f.at(TUESDAY, 12), Actor("staff:s"))
        }
        assertEquals(0, events(view.id, "RESCHEDULED"))
    }

    @Test
    fun `completed and no-show keep the time, need a past booking and send no mail`() {
        val f = Fixture(db)
        val first = book(f, caller(), 10)
        val second = book(f, caller(1), 11)
        val staff = Actor("staff:s")
        refused(HttpStatusCode.UnprocessableEntity, "not_past") { db.finish(CLOCK, first.id, first.version, "COMPLETED", staff) }
        val later = Clock.fixed(f.at(TUESDAY, 18), ZoneOffset.UTC)
        assertEquals("COMPLETED", db.finish(later, first.id, first.version, "COMPLETED", staff).status)
        assertEquals("NO_SHOW", db.finish(later, second.id, second.version, "NO_SHOW", staff).status)
        refused(HttpStatusCode.BadRequest, "bad_status") { db.finish(later, second.id, 3, "CANCELLED", staff) }
        refused(HttpStatusCode.Conflict, "stale_version") { db.finish(later, first.id, first.version, "NO_SHOW", staff) }
        refused(HttpStatusCode.Conflict, "slot_taken") { book(f, caller(2), 10) }
        assertEquals(0, db.count("SELECT count(*) FROM outbox WHERE booking_id = ? AND event <> 'CONFIRMED'", first.id))
        assertEquals(2, db.count("SELECT count(*) FROM audit WHERE booking_id = ?", first.id))
    }
}
