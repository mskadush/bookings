package booking

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val SLOTS = 10L

class RoomPolicyTest {
    private val t = Thresholds(onViewsPerSlot = 20.0, offViewsPerSlot = 5.0, onConflictRate = 0.5, offConflictRate = 0.2)

    private fun p(views: Long, attempts: Long = 0, conflicts: Long = 0, queued: Long = 0) =
        Pressure(views, attempts, conflicts, SLOTS, queued)

    @Test
    fun `off turns on only when views and conflicts are both hot`() {
        assertFalse(t.next(false, p(views = 500)), "views alone")
        assertFalse(t.next(false, p(views = 10, attempts = 10, conflicts = 9)), "conflicts alone")
        assertTrue(t.next(false, p(views = 200, attempts = 10, conflicts = 5)))
        assertFalse(t.next(false, p(views = 199, attempts = 10, conflicts = 5)), "just under the on line")
    }

    @Test
    fun `between the on and off numbers the state does not change`() {
        val between = p(views = 100, attempts = 10, conflicts = 3) // 10 views per slot, 30 percent
        assertFalse(t.next(false, between))
        assertTrue(t.next(true, between))
    }

    @Test
    fun `a signal wobbling around the on line does not flap`() {
        val wobble = listOf(210L, 190L, 205L, 150L, 201L, 120L).map { p(views = it, attempts = 10, conflicts = 6) }
        val states = wobble.runningFold(false) { on, pressure -> t.next(on, pressure) }.drop(1)
        assertEquals(listOf(true, true, true, true, true, true), states)
    }

    @Test
    fun `off needs calm views, calm conflicts and an empty queue`() {
        val calm = p(views = 50, attempts = 10, conflicts = 2)
        assertTrue(t.next(true, calm.copy(queued = 1)), "someone is waiting")
        assertTrue(t.next(true, calm.copy(views = 51)), "views still above off")
        assertTrue(t.next(true, calm.copy(conflicts = 3)), "conflicts still above off")
        assertFalse(t.next(true, calm))
    }

    @Test
    fun `no attempts is a zero conflict rate, no free slots does not divide by zero`() {
        assertFalse(t.next(true, Pressure(0, 0, 0, 0, 0)))
        assertTrue(t.next(false, Pressure(20, 10, 10, 0, 0)))
    }

    @Test
    fun `the off numbers must sit below the on numbers`() {
        assertFailsWith<IllegalArgumentException> { Thresholds(onViewsPerSlot = 5.0, offViewsPerSlot = 5.0) }
        assertFailsWith<IllegalArgumentException> { Thresholds(onConflictRate = 0.2, offConflictRate = 0.3) }
    }

    @Test
    fun `numbers come from the environment`() {
        val env = mapOf("ROOM_ON_VIEWS_PER_SLOT" to "40", "ROOM_OFF_CONFLICT_RATE" to "0.1")
        assertEquals(Thresholds(onViewsPerSlot = 40.0, offConflictRate = 0.1), Thresholds.fromEnv(env))
    }
}
