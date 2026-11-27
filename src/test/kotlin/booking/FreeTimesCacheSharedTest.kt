package booking

import org.junit.jupiter.api.Assumptions
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals

private val DAY: LocalDate = LocalDate.of(2030, 1, 8)
private val NINE = Instant.parse("2030-01-08T09:00:00Z")

private fun sample(): DayData {
    val shift = Span(NINE, NINE.plusSeconds(8 * 3600))
    return DayData(
        ZoneId.of("Europe/London"), DAY, Rules(30, Duration.ofMinutes(15)), Hours(LocalTime.of(9, 0), LocalTime.of(17, 0)),
        listOf(Span(NINE.plusSeconds(3600), NINE.plusSeconds(7200))),
        listOf(AdvisorDay(4, listOf(shift), listOf(Span(NINE, NINE.plusSeconds(1800))), emptyList())),
    )
}

/** What every [SharedDays] must do. The Redis run needs TEST_REDIS_URL and is skipped without it. */
abstract class SharedDaysContract {
    abstract fun shared(): SharedDays?

    @Test
    fun `a day survives the round trip and a missing day is null`() {
        val store = shared()
        Assumptions.assumeTrue(store != null, "TEST_REDIS_URL is not set")
        val shared = store!!
        assertEquals(null, shared.get(1, 2, DAY))
        shared.put(1, 2, sample())
        assertEquals(sample(), shared.get(1, 2, DAY))
        assertEquals(null, shared.get(1, 3, DAY))
    }
}

class MemorySharedDays : SharedDays {
    private val days = ConcurrentHashMap<Triple<Long, Long, LocalDate>, DayData>()

    override fun get(branchId: Long, skillId: Long, day: LocalDate) = days[Triple(branchId, skillId, day)]

    override fun put(branchId: Long, skillId: Long, data: DayData) {
        days[Triple(branchId, skillId, data.day)] = data
    }
}

class MemorySharedDaysTest : SharedDaysContract() {
    override fun shared(): SharedDays = MemorySharedDays()
}

class RedisSharedDaysTest : SharedDaysContract() {
    override fun shared(): SharedDays? = System.getenv("TEST_REDIS_URL")?.let { url ->
        val redis = redisOf(RedisConfig(emptySet(), "booking", url))
        redis.use { it.flushDB() }
        RedisSharedDays(redis)
    }
}

class FreeTimesCacheSharedTest {
    private val shared = MemorySharedDays()
    private var loads = 0

    private fun FreeTimesCache.look() = day(1, 2, DAY) {
        loads++
        sample()
    }

    @Test
    fun `a second instance of the region is served by the shared level, not the database`() {
        val one = FreeTimesCache(shared = shared)
        val two = FreeTimesCache(shared = shared)
        assertEquals(sample(), one.look())
        assertEquals(sample(), two.look())
        assertEquals(1, loads)
    }

    @Test
    fun `an eviction drops the local entry and the next lookup falls through to the shared level`() {
        val cache = FreeTimesCache(shared = shared)
        cache.look()
        cache.evict(1)
        cache.look()
        assertEquals(1, loads, "the shared level still held it")
    }
}

class RedisEvictSharedTest {
    @Test
    fun `a commit drops the changed days only, a schedule write drops the branch`() {
        val url = System.getenv("TEST_REDIS_URL")
        Assumptions.assumeTrue(url != null, "TEST_REDIS_URL is not set")
        val redis = redisOf(RedisConfig(emptySet(), "booking", url!!))
        redis.use { it.flushDB() }
        val shared = RedisSharedDays(redis)
        val other = sample().copy(day = DAY.plusDays(1))
        shared.put(1, 2, sample())
        shared.put(1, 3, sample())
        shared.put(1, 2, other)
        val commit = RedisCommit(redis)
        commit(1, emptyList(), setOf(DAY))
        assertEquals(listOf(null, null, other), listOf(shared.get(1, 2, DAY), shared.get(1, 3, DAY), shared.get(1, 2, other.day)))
        commit(1, emptyList(), null)
        assertEquals(null, shared.get(1, 2, other.day))
    }
}
