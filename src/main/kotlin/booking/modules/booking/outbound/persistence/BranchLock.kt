package booking.modules.booking.outbound.persistence

import booking.modules.booking.outbound.persistence.models.Branches
import booking.platform.infrastructure.ktor.ApiError
import booking.platform.infrastructure.persistence.Db
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import java.util.UUID

/** How a transaction holds the branch row. */
enum class LockMode(val option: ForUpdateOption) {
    /** Schedule writes: waits for every confirm in flight. */
    EXCLUSIVE(ForUpdateOption.ForUpdate),

    /** Confirm: many at once, blocked while a schedule write is open. */
    SHARED(ForUpdateOption.PostgreSQL.ForShare),
}

/**
 * A transaction that already holds its branch lock.
 *
 * Only [inBranchTx] builds one, so no write path can skip the lock.
 */
class BranchTx internal constructor(val branchId: UUID, private val mode: LockMode) {
    /** Refuses a schedule write under a shared lock. */
    internal fun requireExclusive() = check(mode == LockMode.EXCLUSIVE) {
        "schedule writes need the exclusive branch lock"
    }
}

/** The only place that locks a branch row. Rolls back if [block] throws. */
fun <T> Db.inBranchTx(branchId: UUID, mode: LockMode, block: BranchTx.() -> T): T = tx {
    val missing = Branches.select(Branches.id).where { Branches.id eq branchId }.forUpdate(mode.option).empty()
    if (missing) throw ApiError.notFound("branch")
    BranchTx(branchId, mode).block()
}

/** Runs blocking JDBC off the Netty event loop. */
suspend fun <T> blocking(block: () -> T): T = withContext(Dispatchers.IO) { block() }

/** Reads off the event loop. */
suspend fun <T> Db.reading(block: JdbcTransaction.() -> T): T = blocking { tx(block) }
