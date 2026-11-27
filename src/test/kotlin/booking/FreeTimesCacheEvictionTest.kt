package booking

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInstance
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val WAIT_MILLIS = 5000L
private val DAY: LocalDate = LocalDate.of(2030, 1, 8)

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FreeTimesCacheEvictionTest {
    private val db = TestDb.create()
    private val f = Fixture(db)
    private var cache = FreeTimesCache()
    private var loads = 0

    @BeforeEach
    fun fresh() {
        cache = FreeTimesCache()
        loads = 0
    }

    private fun load() = cache.day(f.branchId, 1, DAY) {
        loads++
        DayData(ZoneId.of("UTC"), DAY, Rules(30, Duration.ZERO), null, emptyList(), emptyList())
    }

    @Test
    fun `a commit evicts locally at once, a rollback does not`() {
        db.onBranchCommit.add(cache::evict)
        load()
        runCatching { db.inBranchTx(f.branchId, LockMode.SHARED) { error("boom") } }
        load()
        assertEquals(1, loads)
        db.inBranchTx(f.branchId, LockMode.SHARED) { }
        load()
        assertEquals(2, loads)
    }

    @Test
    fun `another instance's NOTIFY, also a schedule write's, evicts through the listener`() {
        BranchEvents(db.cfg) { id, payload -> if (id == null) cache.clear() else cache.evictFor(id, payload) }.use { events ->
            val deadline = System.currentTimeMillis() + WAIT_MILLIS
            while (!events.listening && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertTrue(events.listening)
            val other = connect(db.cfg) // no onBranchCommit hook: only NOTIFY can reach the cache
            other.use {
                load()
                val before = loads
                it.inBranchTx(f.branchId, LockMode.EXCLUSIVE) { }
                val end = System.currentTimeMillis() + WAIT_MILLIS
                while (loads == before && System.currentTimeMillis() < end) {
                    load()
                    Thread.sleep(50)
                }
                assertTrue(loads > before, "no eviction after the NOTIFY")
            }
        }
    }
}
