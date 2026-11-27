package booking

import org.junit.jupiter.api.Assumptions
import java.time.Duration
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val BRANCH = 7L

/** What every [RoomStore] must do. The Redis run needs TEST_REDIS_URL (redis://host:port) and is skipped without it. */
abstract class RoomStoreContract {
    abstract fun store(): RoomStore?

    private val want = Want(1, LocalDate.of(2030, 1, 8))

    private fun each(block: (RoomStore) -> Unit) {
        val store = store()
        Assumptions.assumeTrue(store != null, "TEST_REDIS_URL is not set")
        block(store!!)
    }

    @Test
    fun `active follows set`() = each {
        assertFalse(it.active(BRANCH))
        it.setActive(BRANCH, true)
        assertTrue(it.active(BRANCH))
        it.setActive(BRANCH, false)
        assertFalse(it.active(BRANCH))
    }

    @Test
    fun `the queue keeps order and a second join keeps the place`() = each {
        it.join(BRANCH, "a", want)
        it.join(BRANCH, "b", want)
        it.join(BRANCH, "a", want)
        assertEquals(listOf("a", "b"), it.head(BRANCH, 10).map { (s, _) -> s })
        assertEquals(1L, it.position(BRANCH, "a"))
        assertEquals(2L, it.position(BRANCH, "b"))
        assertEquals(2L, it.queued(BRANCH))
        assertEquals(want, it.head(BRANCH, 1).single().second)
        it.leave(BRANCH, "a")
        assertNull(it.position(BRANCH, "a"))
        assertEquals(1L, it.position(BRANCH, "b"))
    }

    @Test
    fun `an admission is stored per customer`() = each {
        val token = Admission(5, 1, "2030-01-08T09:03:00Z")
        it.admit(BRANCH, "a", token, Duration.ofMinutes(3))
        assertEquals(token, it.admitted(BRANCH, "a"))
        assertNull(it.admitted(BRANCH, "b"))
    }

    @Test
    fun `hits are counted by kind`() = each {
        repeat(3) { _ -> it.hit(BRANCH, Hit.VIEW) }
        it.hit(BRANCH, Hit.ATTEMPT)
        assertEquals(Counts(3, 1, 0), it.window(BRANCH))
    }
}

class MemoryRoomStoreTest : RoomStoreContract() {
    override fun store(): RoomStore = MemoryRoomStore()
}

class RedisRoomStoreTest : RoomStoreContract() {
    override fun store(): RoomStore? = System.getenv("TEST_REDIS_URL")?.let { url ->
        val redis = redisOf(RedisConfig(emptySet(), "booking", url))
        redis.use { it.flushDB() }
        RedisRoomStore(redis)
    }
}
