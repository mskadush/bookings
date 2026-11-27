package booking

import io.ktor.http.HttpStatusCode
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import java.sql.SQLException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private const val STORM = 40
private const val EXCLUSION = "23P01"
private const val UNIQUE = "23505"

/** A Monday: [TUESDAY] is inside the three days the waiting room counts free times over. */
val EVE: Clock = Clock.fixed(Instant.parse("2030-01-07T00:00:00Z"), ZoneOffset.UTC)
val HOLD: Duration = Duration.ofMinutes(3)

/** A fixture with exactly two free 30-minute times on [TUESDAY]: 09:00 and 09:30. */
fun scarce(db: Db) = Fixture(db).also { it.closure(it.at(TUESDAY, 10), it.at(TUESDAY, 17)) }

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HoldTest {
    private val db = TestDb.create()
    private val pool = Executors.newFixedThreadPool(STORM)

    @AfterAll
    fun stop() {
        pool.shutdownNow()
    }

    private fun Fixture.hold(who: Caller, clock: Clock = EVE): Admission? {
        db.ensureCustomer(who)
        return db.hold(clock, HOLD, branchId, who.subject, Want(typeId, TUESDAY))
    }

    private fun status(id: Long) = db.read { c -> c.query("SELECT status FROM booking WHERE id = ?", id) { it.getString(1) } }.single()

    private fun refused(status: HttpStatusCode, code: String, block: () -> Unit) {
        val e = assertFailsWith<ApiError> { block() }
        assertEquals(status to code, e.status to e.code)
    }

    @Test
    fun `a hold takes the earliest time and hides it from everyone else`() {
        val f = scarce(db)
        assertEquals(2, db.freeSlots(EVE, f.branchId))
        val first = assertNotNull(f.hold(caller(1)))
        assertEquals("HELD", status(first.bookingId))
        assertEquals(1, db.freeSlots(EVE, f.branchId))
        assertNotNull(f.hold(caller(2)))
        assertNull(f.hold(caller(3)), "nothing left")
        assertEquals(0, db.freeSlots(EVE, f.branchId))
    }

    @Test
    fun `hold admission never exceeds free slots under concurrency`() {
        val f = scarce(db)
        val people = (1..STORM).map { caller(it).also(db::ensureCustomer) }
        val go = CountDownLatch(1)
        val results = people.map { who ->
            pool.submit(Callable { go.await(); db.hold(EVE, HOLD, f.branchId, who.subject, Want(f.typeId, TUESDAY)) })
        }
        go.countDown()
        assertEquals(2, results.count { it.get() != null })
        assertEquals(2, db.count("SELECT count(*) FROM booking WHERE branch_id = ? AND status = 'HELD'", f.branchId))
        assertEquals(0, db.freeSlots(EVE, f.branchId))
    }

    @Test
    fun `held rows block double booking in the confirm and in the constraints`() {
        val f = scarce(db)
        f.hold(caller(1))
        f.hold(caller(2))
        refused(HttpStatusCode.Conflict, "slot_taken") {
            db.confirm(EVE, caller(3), ConfirmRequest(f.branchId, f.typeId, f.at(TUESDAY, 9).toString()))
        }
        val nine = f.at(TUESDAY, 9)
        val state = assertFailsWith<SQLException> { f.book(f.customer(), f.advisorId, nine, f.at(TUESDAY, 9, 30)) }
        assertEquals(EXCLUSION, state.sqlState)
        val held = db.insert("SELECT customer_id FROM booking WHERE branch_id = ? AND status = 'HELD' LIMIT 1", f.branchId)
        val again = assertFailsWith<SQLException> { f.book(held, f.advisor(), f.at(TUESDAY, 13), f.at(TUESDAY, 13, 30)) }
        assertEquals(UNIQUE, again.sqlState)
    }

    @Test
    fun `a customer with a booking that day is refused a hold`() {
        val f = scarce(db)
        val who = caller(1)
        assertNotNull(f.hold(who))
        refused(HttpStatusCode.Conflict, "one_booking_per_day") { f.hold(who) }
    }

    @Test
    fun `the sweeper cancels expired holds only, without mail, and frees the time`() {
        val f = scarce(db)
        val kept = assertNotNull(f.hold(caller(1)))
        val later = Clock.fixed(EVE.instant().plus(HOLD).plusSeconds(1), ZoneOffset.UTC)
        val lapsed = assertNotNull(f.hold(caller(2), EVE))
        db.exec("UPDATE booking SET hold_expires_at = ? WHERE id = ?", later.instant().plusSeconds(60), kept.bookingId)
        assertEquals(0, db.sweepExpiredHolds(EVE.instant()), "nothing has expired yet")
        assertEquals(1, db.sweepExpiredHolds(later.instant()))
        assertEquals("CANCELLED", status(lapsed.bookingId))
        assertEquals("HELD", status(kept.bookingId))
        assertEquals(0, db.count("SELECT count(*) FROM outbox WHERE booking_id = ?", lapsed.bookingId))
        assertEquals(2, db.count("SELECT count(*) FROM audit WHERE booking_id = ?", lapsed.bookingId))
        assertNull(db.read { c -> c.query("SELECT hold_expires_at FROM booking WHERE id = ?", lapsed.bookingId) { it.getObject(1) } }.single())
        assertEquals(1, db.freeSlots(EVE, f.branchId))
        assertEquals(0, db.sweepExpiredHolds(later.instant()), "a second pass has nothing to do")
    }

    @Test
    fun `two sweepers at once cancel each hold once`() {
        val f = scarce(db)
        f.hold(caller(1))
        f.hold(caller(2))
        val later = EVE.instant().plus(HOLD).plusSeconds(1)
        val go = CountDownLatch(1)
        val swept = (1..4).map { pool.submit(Callable { go.await(); db.sweepExpiredHolds(later) }) }
        go.countDown()
        assertEquals(2, swept.sumOf { it.get() })
    }

    @Test
    fun `confirming a hold makes it a booking and queues the mail`() {
        db.sweepExpiredHolds(EVE.instant().plus(Duration.ofDays(1))) // the database is shared: drop other tests' leftovers
        val f = scarce(db)
        val who = caller(1)
        val hold = assertNotNull(f.hold(who))
        val view = db.confirmHold(EVE, hold.bookingId, hold.version, who.subject)
        assertEquals(listOf("CONFIRMED", hold.version + 1), listOf(view.status, view.version))
        assertEquals("CONFIRMED", status(hold.bookingId))
        assertEquals(1, db.count("SELECT count(*) FROM outbox WHERE booking_id = ? AND event = 'CONFIRMED'", hold.bookingId))
        assertEquals(0, db.sweepExpiredHolds(EVE.instant().plus(Duration.ofDays(1))), "a confirmed booking is not swept")
    }

    @Test
    fun `a hold is confirmed only by its owner, at its version, before it lapses`() {
        val f = scarce(db)
        val who = caller(1)
        val hold = assertNotNull(f.hold(who))
        refused(HttpStatusCode.NotFound, "booking_not_found") { db.confirmHold(EVE, hold.bookingId, hold.version, "other") }
        refused(HttpStatusCode.Conflict, "stale_version") { db.confirmHold(EVE, hold.bookingId, 9, who.subject) }
        val late = Clock.fixed(EVE.instant().plus(HOLD).plusSeconds(1), ZoneOffset.UTC)
        refused(HttpStatusCode.Conflict, "hold_expired") { db.confirmHold(late, hold.bookingId, hold.version, who.subject) }
        db.sweepExpiredHolds(late.instant())
        val swept = db.read { c -> c.query("SELECT version FROM booking WHERE id = ?", hold.bookingId) { it.getInt(1) } }.single()
        refused(HttpStatusCode.Conflict, "not_held") { db.confirmHold(late, hold.bookingId, swept, who.subject) }
    }

    @Test
    fun `a closure placed over a hold makes the confirm fail as hold_lost`() {
        val f = scarce(db)
        val who = caller(1)
        val hold = assertNotNull(f.hold(who))
        f.closure(f.at(TUESDAY, 9), f.at(TUESDAY, 10))
        refused(HttpStatusCode.Conflict, "hold_lost") { db.confirmHold(EVE, hold.bookingId, hold.version, who.subject) }
    }

    @Test
    fun `a direct confirm of the customer's own live hold confirms that row, not a HELD replay`() {
        val f = scarce(db)
        val who = caller(1)
        val hold = assertNotNull(f.hold(who))
        val nine = ConfirmRequest(f.branchId, f.typeId, f.at(TUESDAY, 9).toString())
        val view = db.confirm(EVE, who, nine)
        assertEquals(listOf(hold.bookingId, "CONFIRMED", hold.version + 1), listOf(view.id, view.status, view.version))
        assertEquals("CONFIRMED", status(hold.bookingId))
        assertEquals(1, db.count("SELECT count(*) FROM outbox WHERE booking_id = ? AND event = 'CONFIRMED'", hold.bookingId))
        assertEquals(view, db.confirm(EVE, who, nine), "the replay of a confirmed booking")
        assertEquals(1, db.count("SELECT count(*) FROM booking WHERE branch_id = ?", f.branchId))
    }

    @Test
    fun `a direct confirm of a different time while the hold is live is one_booking_per_day`() {
        val f = scarce(db)
        val who = caller(1)
        f.hold(who)
        refused(HttpStatusCode.Conflict, "one_booking_per_day") {
            db.confirm(EVE, who, ConfirmRequest(f.branchId, f.typeId, f.at(TUESDAY, 9, 30).toString()))
        }
    }

    @Test
    fun `a direct confirm after the hold lapsed cancels it and books afresh`() {
        val f = scarce(db)
        val who = caller(1)
        val hold = assertNotNull(f.hold(who))
        val late = Clock.fixed(EVE.instant().plus(HOLD).plusSeconds(1), ZoneOffset.UTC)
        val view = db.confirm(late, who, ConfirmRequest(f.branchId, f.typeId, f.at(TUESDAY, 9).toString()))
        assertEquals("CONFIRMED", view.status)
        assertEquals(false, view.id == hold.bookingId)
        assertEquals("CANCELLED", status(hold.bookingId))
        assertEquals(1, db.count("SELECT count(*) FROM booking WHERE branch_id = ? AND status = 'CONFIRMED'", f.branchId))
    }
}
