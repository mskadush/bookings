package booking.modules.booking.outbound.persistence

import booking.models.BranchId
import booking.modules.booking.outbound.persistence.models.Branches
import booking.platform.infrastructure.ktor.notFound
import booking.platform.infrastructure.persistence.Db
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.select

/** How a transaction holds the branch row. */
enum class LockMode(val option: ForUpdateOption) {
    /** Schedule writes: waits for every confirm in flight. */
    EXCLUSIVE(ForUpdateOption.ForUpdate),

    /** Confirm: many at once, blocked while a schedule write is open. */
    SHARED(ForUpdateOption.PostgreSQL.ForShare),
}

/**
 * Proof that a transaction is open: repository reads take it as their receiver, so they cannot run outside one.
 *
 * Only [reading] and [inBranchTx] build one.
 */
open class ReadTx internal constructor()

/**
 * A transaction that already holds its branch lock.
 *
 * Only [inBranchTx] builds one, so no write path can skip the lock.
 */
class BranchTx internal constructor(val branchId: BranchId, private val mode: LockMode) : ReadTx() {
    /** Refuses a schedule write under a shared lock. */
    internal fun requireExclusive() = check(mode == LockMode.EXCLUSIVE) {
        "schedule writes need the exclusive branch lock"
    }
}

/** The only place that locks a branch row. Rolls back if [block] throws. */
fun <T> Db.inBranchTx(branchId: BranchId, mode: LockMode, block: BranchTx.() -> T): T = tx {
    val missing = Branches.select(Branches.id).where { Branches.id eq branchId.value }.forUpdate(mode.option).empty()
    if (missing) throw notFound("branch")
    BranchTx(branchId, mode).block()
}

/** Runs [inBranchTx] off the Netty event loop. */
class BranchLock(private val db: Db) {
    /** Locks [branchId] in [mode], runs [block] on the IO dispatcher and commits, or rolls back if it throws. */
    suspend fun <T> run(branchId: BranchId, mode: LockMode, block: BranchTx.() -> T): T =
        blocking { db.inBranchTx(branchId, mode, block) }
}

/** Runs blocking JDBC off the Netty event loop. */
suspend fun <T> blocking(block: () -> T): T = withContext(Dispatchers.IO) { block() }

/** Runs [block] in one transaction on the calling thread, for workers that are not on the event loop. */
fun <T> Db.inTx(block: ReadTx.() -> T): T = tx { ReadTx().block() }

/** Reads off the event loop. */
suspend fun <T> Db.reading(block: ReadTx.() -> T): T = blocking { inTx(block) }
