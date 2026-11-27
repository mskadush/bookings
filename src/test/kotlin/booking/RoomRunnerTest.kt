package booking

import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInstance
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val WEDNESDAY: LocalDate = TUESDAY.plusDays(1)

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RoomRunnerTest {
    private val db = TestDb.create()
    private val store = MemoryRoomStore()
    private val room = WaitingRoom(store)
    private val runner = RoomRunner(db, store, EVE, RoomConfig(HOLD, Thresholds()))

    @BeforeEach
    fun quiet() {
        db.exec("UPDATE branch SET waiting_room_mode = 'OFF'")
    }

    private fun mode(f: Fixture, mode: String) = db.exec("UPDATE branch SET waiting_room_mode = ? WHERE id = ?", mode, f.branchId)

    private fun Fixture.join(who: Caller, day: LocalDate = TUESDAY) {
        db.ensureCustomer(who)
        store.join(branchId, who.subject, Want(typeId, day))
    }

    @Test
    fun `mode ON turns the room on and OFF branches are left alone`() {
        val f = scarce(db)
        runner.tick()
        assertFalse(store.active(f.branchId))
        mode(f, "ON")
        runner.tick()
        assertTrue(store.active(f.branchId))
    }

    @Test
    fun `it admits as many customers as there are free times, in queue order`() {
        val f = scarce(db)
        mode(f, "ON")
        val people = (1..5).map { caller(it).also { who -> f.join(who) } }
        runner.tick()
        val admitted = people.map { store.admitted(f.branchId, it.subject) }
        assertEquals(listOf(true, true, false, false, false), admitted.map { it != null })
        assertEquals(2, db.count("SELECT count(*) FROM booking WHERE branch_id = ? AND status = 'HELD'", f.branchId))
        assertEquals(1L, store.position(f.branchId, people[2].subject))
        assertEquals(3L, store.queued(f.branchId))
        runner.tick()
        assertEquals(2, db.count("SELECT count(*) FROM booking WHERE branch_id = ? AND status = 'HELD'", f.branchId))
        assertEquals(3L, store.queued(f.branchId), "still waiting: no time left")
    }

    @Test
    fun `a time that frees up goes to the next in line`() {
        val f = scarce(db)
        mode(f, "ON")
        val people = (1..3).map { caller(it).also { who -> f.join(who) } }
        runner.tick()
        val first = assertNotNull(store.admitted(f.branchId, people[0].subject))
        db.exec("UPDATE booking SET hold_expires_at = ? WHERE id = ?", EVE.instant().minusSeconds(1), first.bookingId)
        db.sweepExpiredHolds(EVE.instant())
        runner.tick()
        assertNotNull(store.admitted(f.branchId, people[2].subject))
        assertEquals(0L, store.queued(f.branchId))
    }

    @Test
    fun `a wish with nothing free keeps its place and does not block the one behind it`() {
        val f = scarce(db)
        mode(f, "ON")
        val stuck = caller(1).also { f.join(it, WEDNESDAY) }
        val next = caller(2).also { f.join(it) }
        runner.tick()
        assertNull(store.admitted(f.branchId, stuck.subject))
        assertEquals(1L, store.position(f.branchId, stuck.subject))
        assertNotNull(store.admitted(f.branchId, next.subject))
    }

    @Test
    fun `a customer who already booked that day is dropped from the queue`() {
        val f = scarce(db)
        mode(f, "ON")
        val who = caller(1).also { f.join(it) }
        runner.tick()
        f.join(who)
        runner.tick()
        assertNull(store.position(f.branchId, who.subject))
        assertEquals(1, db.count("SELECT count(*) FROM booking WHERE branch_id = ? AND status = 'HELD'", f.branchId))
    }

    @Test
    fun `AUTO goes on when views and conflicts run hot and stays on until it is calm and empty`() {
        val f = scarce(db)
        mode(f, "AUTO")
        runner.tick()
        assertFalse(store.active(f.branchId))
        repeat(500) { store.hit(f.branchId, Hit.VIEW) }
        repeat(10) { store.hit(f.branchId, Hit.ATTEMPT) }
        repeat(9) { store.hit(f.branchId, Hit.CONFLICT) }
        runner.tick()
        assertTrue(store.active(f.branchId))
        val waiting = caller(1).also { f.join(it) }
        store.calm(f.branchId)
        runner.tick()
        assertNotNull(store.admitted(f.branchId, waiting.subject))
        runner.tick()
        assertFalse(store.active(f.branchId), "calm and nobody waiting: off")
    }

    @Test
    fun `a queue keeps the room on while its views have gone quiet`() {
        val f = scarce(db)
        mode(f, "AUTO")
        store.setActive(f.branchId, true)
        repeat(3) { caller(it).also { who -> f.join(who, WEDNESDAY) } }
        runner.tick()
        assertTrue(store.active(f.branchId))
    }

    @Test
    fun `a scheduled window turns the room on whatever the traffic`() {
        val f = scarce(db)
        mode(f, "AUTO")
        val from = EVE.instant().minusSeconds(60)
        db.exec(
            "INSERT INTO waiting_room_window (branch_id, period) VALUES (?, tstzrange(?, ?, '[)'))",
            f.branchId, from, from.plusSeconds(3600),
        )
        runner.tick()
        assertTrue(store.active(f.branchId))
        db.exec("DELETE FROM waiting_room_window WHERE branch_id = ?", f.branchId)
        runner.tick()
        assertFalse(store.active(f.branchId))
    }

    @Test
    fun `a confirm is refused with 429 while the room is on, and counted while it is off`() = runBlocking<Unit> {
        val f = scarce(db)
        room.before(f.branchId)
        assertEquals(1, room.observe(f.branchId) { 1 })
        val conflict = assertFailsWith<ApiError> {
            room.observe(f.branchId) { throw ApiError(HttpStatusCode.Conflict, "slot_taken") }
        }
        assertEquals("slot_taken", conflict.code)
        assertEquals(Counts(0, 2, 1), store.window(f.branchId))
        store.setActive(f.branchId, true)
        val refused = assertFailsWith<ApiError> { room.before(f.branchId) }
        assertEquals(HttpStatusCode.TooManyRequests to "waiting_room", refused.status to refused.code)
    }

    @Test
    fun `joining needs the room on and reports the place, then the hold`() {
        val f = scarce(db)
        val who = caller(1).also { db.ensureCustomer(it) }
        val off = assertFailsWith<ApiError> { room.join(f.branchId, who.subject, Want(f.typeId, TUESDAY)) }
        assertEquals("waiting_room_off", off.code)
        mode(f, "ON")
        runner.tick()
        assertEquals(RoomStatus(true, "QUEUED", 1), room.join(f.branchId, who.subject, Want(f.typeId, TUESDAY)))
        assertEquals(RoomStatus(true, "QUEUED", 1), room.join(f.branchId, who.subject, Want(f.typeId, TUESDAY)))
        runner.tick()
        val status = room.status(f.branchId, who.subject)
        assertEquals("ADMITTED", status.state)
        assertNotNull(status.hold)
        assertEquals("NOT_QUEUED", room.status(f.branchId, "stranger").state)
    }
}
