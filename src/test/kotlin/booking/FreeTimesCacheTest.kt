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

    private fun load(branchId: Long = 1, skillId: Long = 1) = cache.day(branchId, skillId, DAY) {
        loads++
        DayData(ZoneId.of("UTC"), DAY, Rules(30, Duration.ZERO), null, emptyList(), emptyList())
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
        nanos.addAndGet(Duration.ofSeconds(59).toNanos())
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
}
