package booking

import booking.models.BranchId
import booking.modules.booking.domain.models.Hours
import booking.modules.booking.domain.models.ShiftKind
import booking.modules.booking.domain.models.Span
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.LockMode
import booking.modules.booking.outbound.persistence.addClosure
import booking.modules.booking.outbound.persistence.addShift
import booking.modules.booking.outbound.persistence.grantSkill
import booking.modules.booking.outbound.persistence.inBranchTx
import booking.modules.booking.outbound.persistence.putOpeningHours
import booking.modules.booking.outbound.persistence.removeClosure
import booking.modules.booking.outbound.persistence.removeShift
import booking.modules.booking.outbound.persistence.revokeSkill
import booking.modules.booking.outbound.persistence.setActive
import za.skadush.framework.models.ModulithException
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BranchLockTest {
    private val db = TestDb.create()
    private val f = Fixture(db)
    private val pool = Executors.newCachedThreadPool()
    private val span = Span(f.at(TUESDAY, 12), f.at(TUESDAY, 13))

    @AfterAll
    fun stop() {
        pool.shutdownNow()
    }

    /** Every schedule write path, with the rows it needs created first. */
    private fun writePaths(): Map<String, BranchTx.() -> Unit> {
        val closure = f.closure(f.at(TUESDAY, 14), f.at(TUESDAY, 15))
        val shift = f.shift(f.advisorId, f.at(TUESDAY, 15), f.at(TUESDAY, 16), "LEAVE")
        return mapOf(
            "putOpeningHours" to fun BranchTx.() {
                putOpeningHours(DayOfWeek.MONDAY, Hours(LocalTime.of(8, 0), LocalTime.of(18, 0)))
            },
            "addClosure" to fun BranchTx.() { addClosure(span, "x") },
            "removeClosure" to fun BranchTx.() { removeClosure(closure) },
            "addShift" to fun BranchTx.() { addShift(f.advisorId, span, ShiftKind.LEAVE) },
            "removeShift" to fun BranchTx.() { removeShift(f.advisorId, shift) },
            "grantSkill" to fun BranchTx.() { grantSkill(f.advisorId, f.skillId) },
            "revokeSkill" to fun BranchTx.() { revokeSkill(f.advisorId, f.skillId) },
            "setActive" to fun BranchTx.() { setActive(f.advisorId, true) },
        )
    }

    /** Holds the branch lock until [release] is counted down. */
    private fun hold(mode: LockMode, release: CountDownLatch): Future<*> {
        val held = CountDownLatch(1)
        val job = pool.submit {
            db.inBranchTx(f.branchId, mode) {
                held.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        assertTrue(held.await(5, TimeUnit.SECONDS))
        return job
    }

    private fun someoneWaitsOnALock(): Boolean = db.count(
        "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND datname = current_database()",
    ) > 0

    private fun awaitBlocked(job: Future<*>) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!someoneWaitsOnALock() && System.nanoTime() < deadline) Thread.sleep(20)
        assertTrue(someoneWaitsOnALock(), "the write never reached the lock")
        assertFalse(job.isDone, "the write finished while the lock was held")
    }

    @Test
    fun `every schedule write waits for a shared holder`() {
        for ((name, write) in writePaths()) {
            val release = CountDownLatch(1)
            val holder = hold(LockMode.SHARED, release)
            val job = pool.submit { db.inBranchTx(f.branchId, LockMode.EXCLUSIVE, write) }
            try {
                awaitBlocked(job)
            } finally {
                release.countDown()
            }
            holder.get(5, TimeUnit.SECONDS)
            job.get(5, TimeUnit.SECONDS)
            println("blocked then ran: $name")
        }
    }

    @Test
    fun `a second exclusive waits and a confirm waits for an exclusive`() {
        for (second in listOf(LockMode.EXCLUSIVE, LockMode.SHARED)) {
            val release = CountDownLatch(1)
            val holder = hold(LockMode.EXCLUSIVE, release)
            val job = pool.submit { db.inBranchTx(f.branchId, second) { } }
            try {
                awaitBlocked(job)
            } finally {
                release.countDown()
            }
            holder.get(5, TimeUnit.SECONDS)
            job.get(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `shared holders do not block each other`() {
        val release = CountDownLatch(1)
        val holder = hold(LockMode.SHARED, release)
        try {
            pool.submit { db.inBranchTx(f.branchId, LockMode.SHARED) { } }.get(5, TimeUnit.SECONDS)
        } finally {
            release.countDown()
        }
        holder.get(5, TimeUnit.SECONDS)
    }

    @Test
    fun `a write under a shared lock is refused`() {
        for ((_, write) in writePaths()) {
            assertFailsWith<IllegalStateException> { db.inBranchTx(f.branchId, LockMode.SHARED, write) }
        }
    }

    @Test
    fun `an unknown branch is not found`() {
        assertFailsWith<ModulithException> { db.inBranchTx(BranchId(UUID.randomUUID()), LockMode.SHARED) { } }
    }
}
