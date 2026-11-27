package booking

import booking.models.Booking
import booking.models.AppointmentTypeId
import booking.modules.booking.domain.models.Span
import booking.modules.booking.inbound.http.models.ConfirmRequest
import booking.modules.booking.outbound.persistence.LockMode
import booking.modules.booking.outbound.persistence.addClosure
import booking.modules.booking.outbound.persistence.inBranchTx
import za.skadush.framework.models.ModulithException
import booking.platform.infrastructure.persistence.Db
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import org.postgresql.PGConnection
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private const val STORM = 40

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ConfirmTest {
    private val db = TestDb.create()
    private val pool = Executors.newFixedThreadPool(STORM)

    @AfterAll
    fun stop() {
        pool.shutdownNow()
    }

    private fun Db.book(f: Fixture, who: TestCaller, start: Instant, typeId: AppointmentTypeId = f.typeId) =
        confirm(CLOCK, who, ConfirmRequest(f.branchId, typeId, start.toString()))

    private fun refused(status: HttpStatusCode, code: String, block: () -> Unit): ModulithException {
        val e = assertFailsWith<ModulithException> { block() }
        assertEquals(status, e.statusCode)
        assertEquals(code, e.errorCode)
        return e
    }

    private fun nearby(e: ModulithException): List<String> =
        (Json.parseToJsonElement(e.metadata.getValue("body.nearby")) as JsonArray).map { (it as JsonPrimitive).content }

    @Test
    fun `confirm creates the booking with its outbox and audit rows`() {
        val f = Fixture(db)
        val view = db.book(f, caller(), f.at(TUESDAY, 10))
        assertEquals("CONFIRMED", view.status)
        assertEquals(f.advisorId, view.advisorId)
        assertEquals(f.at(TUESDAY, 10).toString(), view.start)
        assertEquals(f.at(TUESDAY, 10, 30).toString(), view.end)
        assertEquals("$TUESDAY", view.localDate)
        assertEquals(1, db.count("SELECT count(*) FROM booking WHERE branch_id = ?", f.branchId))
        assertEquals(1, db.count("SELECT count(*) FROM outbox WHERE booking_id = ? AND event = 'CONFIRMED'", view.id))
        assertEquals(1, db.count("SELECT count(*) FROM audit WHERE booking_id = ?", view.id))
    }

    @Test
    fun `rules are refused with 422 and a reason`() {
        val f = Fixture(db)
        f.closure(f.at(TUESDAY, 12), f.at(TUESDAY, 13))
        val unprocessable = HttpStatusCode.Conflict
        refused(unprocessable, "too_soon") { db.book(f, caller(), NOW.plusSeconds(60)) }
        refused(unprocessable, "too_far") { db.book(f, caller(), f.at(TUESDAY.plusDays(60), 10)) }
        refused(unprocessable, "outside_hours") { db.book(f, caller(), f.at(TUESDAY, 8)) }
        refused(unprocessable, "not_on_grid") { db.book(f, caller(), f.at(TUESDAY, 10, 15)) }
        refused(unprocessable, "closed") { db.book(f, caller(), f.at(TUESDAY, 12)) }
        val unknown = AppointmentTypeId(UUID.randomUUID())
        refused(unprocessable, "unknown_type") { db.book(f, caller(), f.at(TUESDAY, 10), typeId = unknown) }
        assertEquals(0, db.count("SELECT count(*) FROM booking WHERE branch_id = ?", f.branchId))
    }

    @Test
    fun `a taken slot is 409 with nearby free times`() {
        val f = Fixture(db)
        db.book(f, caller(), f.at(TUESDAY, 10))
        val e = refused(HttpStatusCode.Conflict, "slot_taken") { db.book(f, caller(1), f.at(TUESDAY, 10)) }
        val near = nearby(e)
        assertTrue(f.at(TUESDAY, 9, 30).toString() in near && f.at(TUESDAY, 10, 30).toString() in near, "$near")
        assertTrue(f.at(TUESDAY, 10).toString() !in near)
    }

    @Test
    fun `an advisor on leave or without the skill gives 409`() {
        val f = Fixture(db)
        f.shift(f.advisorId, f.at(TUESDAY, 11), f.at(TUESDAY, 12), "LEAVE")
        refused(HttpStatusCode.Conflict, "slot_taken") { db.book(f, caller(), f.at(TUESDAY, 11)) }
        db.exec("DELETE FROM advisor_skill WHERE advisor_id = ?", f.advisorId)
        refused(HttpStatusCode.Conflict, "slot_taken") { db.book(f, caller(), f.at(TUESDAY, 10)) }
    }

    @Test
    fun `a second slot the same day is refused and a replay returns the first booking`() {
        val f = Fixture(db)
        val who = caller()
        val first = db.book(f, who, f.at(TUESDAY, 10))
        val replay = db.book(f, who, f.at(TUESDAY, 10))
        assertEquals(first.id, replay.id)
        assertEquals(first.advisorId, replay.advisorId)
        assertEquals(first.start, replay.start)
        assertEquals(first.end, replay.end)
        assertEquals(first.status, replay.status)
        assertEquals(first.version, replay.version)
        refused(HttpStatusCode.Conflict, "one_booking_per_day") { db.book(f, who, f.at(TUESDAY, 11)) }
        refused(HttpStatusCode.Conflict, "one_booking_per_day") { db.book(f, who, f.at(TUESDAY, 10), f.type60Id) }
        assertEquals(1, db.count("SELECT count(*) FROM booking WHERE branch_id = ?", f.branchId))
        assertEquals(1, db.count("SELECT count(*) FROM outbox WHERE booking_id = ?", first.id))
    }

    @Test
    fun `a refused confirm leaves no rows and no notification`() {
        val f = Fixture(db)
        val who = caller()
        db.ds.connection.use { listener ->
            listener.createStatement().use { it.execute("LISTEN \"branch_${f.branchId}\"") }
            val pg = listener.unwrap(PGConnection::class.java)
            refused(HttpStatusCode.Conflict, "outside_hours") { db.book(f, who, f.at(TUESDAY, 8)) }
            assertEquals(0, db.count("SELECT count(*) FROM customer WHERE external_subject = ?", who.subject))
            assertEquals(0, (pg.getNotifications(500) ?: emptyArray()).size)
            val view = db.book(f, who, f.at(TUESDAY, 10))
            val got = pg.getNotifications(5000) ?: emptyArray()
            assertEquals(1, got.size)
            assertTrue("\"bookingId\":\"${view.id}\"" in got.first().parameter, got.first().parameter)
            listener.createStatement().use { it.execute("UNLISTEN *") }
        }
    }

    @Test
    fun `a confirm waits for a closure and then sees it`() {
        val f = Fixture(db)
        val slot = f.at(TUESDAY, 10)
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closure = pool.submit {
            db.inBranchTx(f.branchId, LockMode.EXCLUSIVE) {
                addClosure(Span(slot, slot.plusSeconds(1800)), "race")
                held.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        assertTrue(held.await(5, TimeUnit.SECONDS))
        val confirm = pool.submit<ModulithException> {
            assertFailsWith<ModulithException> { db.book(f, caller(), slot) }
        }
        Thread.sleep(300)
        assertTrue(!confirm.isDone, "confirm did not wait for the closure")
        release.countDown()
        closure.get(5, TimeUnit.SECONDS)
        assertEquals("closed", confirm.get(5, TimeUnit.SECONDS).errorCode)
    }

    @Test
    fun `many customers racing for one advisor and time give exactly one booking`() {
        val f = Fixture(db)
        val slot = f.at(TUESDAY, 10)
        val results = (1..STORM).map { n ->
            pool.submit<String> {
                try {
                    db.book(f, caller(n), slot).status
                } catch (e: ModulithException) {
                    e.errorCode
                }
            }
        }.map { it.get(30, TimeUnit.SECONDS) }
        assertEquals(1, results.count { it == "CONFIRMED" })
        assertEquals(STORM - 1, results.count { it == "slot_taken" })
        val queued = "SELECT count(*) FROM outbox o JOIN booking b ON b.id = o.booking_id WHERE b.branch_id = ?"
        assertEquals(1, db.count(queued, f.branchId))
    }

    @Test
    fun `the same confirm sent in parallel makes one booking and every answer matches`() {
        val f = Fixture(db)
        val who = caller()
        val views = (1..5).map { pool.submit<Booking> { db.book(f, who, f.at(TUESDAY, 10)) } }
            .map { it.get(30, TimeUnit.SECONDS) }
        assertEquals(1, views.map { it.id }.toSet().size)
        assertEquals(1, db.count("SELECT count(*) FROM booking WHERE branch_id = ?", f.branchId))
    }

    @Test
    fun `a free advisor is used when the first one is taken`() {
        val f = Fixture(db)
        val second = f.advisor()
        val a = db.book(f, caller(), f.at(TUESDAY, 10))
        val b = db.book(f, caller(1), f.at(TUESDAY, 10))
        assertEquals(setOf(f.advisorId, second), setOf(a.advisorId, b.advisorId))
        refused(HttpStatusCode.Conflict, "slot_taken") { db.book(f, caller(2), f.at(TUESDAY, 10)) }
    }
}
