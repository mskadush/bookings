package booking

import com.github.benmanes.caffeine.cache.Ticker
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

private val DAY: LocalDate = LocalDate.of(2030, 1, 8)

class FreeTimesCacheTest {
    private val nanos = AtomicLong()
    private val cache = FreeTimesCache(Ticker { nanos.get() })
    private var loads = 0

    private fun load(branchId: Long = 1, skillId: Long = 1, day: LocalDate = DAY) = cache.day(branchId, skillId, day) {
        loads++
        DayData(ZoneId.of("UTC"), day, Rules(30, Duration.ZERO), null, emptyList(), emptyList())
    }

    @Test
    fun `a second lookup of the same key is a hit and loads nothing`() {
        val first = load()
        assertSame(first, load())
        assertEquals(1, loads)
        assertEquals(0.5, cache.hitRate())
    }

    @Test
    fun `keys differ by skill and branch`() {
        load()
        load(skillId = 2)
        load(branchId = 2)
        assertEquals(3, loads)
    }

    @Test
    fun `evicting a branch drops all its entries and no other branch's`() {
        load()
        load(skillId = 2)
        load(branchId = 2)
        cache.evict(1)
        load()
        load(skillId = 2)
        load(branchId = 2)
        assertEquals(5, loads)
    }

    @Test
    fun `an entry expires after the TTL`() {
        load()
        nanos.addAndGet(Duration.ofSeconds(299).toNanos())
        load()
        assertEquals(1, loads)
        nanos.addAndGet(Duration.ofSeconds(2).toNanos())
        load()
        assertEquals(2, loads)
    }

    @Test
    fun `clear drops everything`() {
        load()
        cache.clear()
        load()
        assertEquals(2, loads)
    }

    @Test
    fun `evicting days drops those days of every skill and keeps the other days and branches`() {
        val next = DAY.plusDays(1)
        load()
        load(skillId = 2)
        load(day = next)
        load(branchId = 2)
        cache.evict(1, setOf(DAY))
        load()
        load(skillId = 2)
        assertEquals(6, loads)
        load(day = next)
        load(branchId = 2)
        assertEquals(6, loads)
    }

    @Test
    fun `a NOTIFY payload names the days to evict, none or garbage means the whole branch`() {
        val next = DAY.plusDays(1)
        load()
        load(day = next)
        cache.evictFor(1, """{"branchId":1,"event":"RESCHEDULED","days":["$DAY"]}""")
        load(day = next)
        assertEquals(2, loads)
        load()
        assertEquals(3, loads)
        cache.evictFor(1, """{"branchId":1,"event":"SCHEDULE"}""")
        load(day = next)
        assertEquals(4, loads)
        cache.evictFor(1, "not json")
        load()
        assertEquals(5, loads)
    }
}
