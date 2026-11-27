package booking

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager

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
class BranchTx internal constructor(val branchId: Long, private val mode: LockMode) {
    /** Refuses a schedule write under a shared lock. */
    internal fun requireExclusive() = check(mode == LockMode.EXCLUSIVE) {
        "schedule writes need the exclusive branch lock"
    }
}

/** The only place that locks a branch row. Rolls back if [block] throws; after a commit, runs [Db.onBranchCommit]. */
fun <T> Db.inBranchTx(branchId: Long, mode: LockMode, block: BranchTx.() -> T): T = txIn(branchId, mode, block)
    .also { onBranchCommit.forEach { it(branchId) } }

private fun <T> Db.txIn(branchId: Long, mode: LockMode, block: BranchTx.() -> T): T = tx {
    val missing = Branches.select(Branches.id).where { Branches.id eq branchId }.forUpdate(mode.option).empty()
    if (missing) throw ApiError.notFound("branch")
    BranchTx(branchId, mode).block().also {
        // Schedule writes change free times without a booking, so they notify too (delivered on commit).
        if (mode == LockMode.EXCLUSIVE) notifyBranch(branchId, """{"branchId":$branchId,"event":"SCHEDULE"}""")
    }
}

// NOTIFY has no DSL form; pg_notify takes the channel and payload as parameters.
private fun notifyBranch(branchId: Long, payload: String) {
    val text = TextColumnType()
    TransactionManager.current().exec("SELECT pg_notify(?, ?)", listOf(text to "branch_$branchId", text to payload))
}

/** Mail (when [mail]), audit and NOTIFY for one change, in the change's own transaction. */
internal fun BranchTx.record(bookingId: Long, what: String, version: Int, who: String, mail: Boolean = true) {
    val payload = buildJsonObject {
        put("bookingId", bookingId)
        put("branchId", branchId)
        put("event", what)
        put("version", version)
    }.toString()
    if (mail) {
        Outbox.insert {
            it[Outbox.bookingId] = bookingId
            it[event] = what
            it[Outbox.version] = version
            it[Outbox.payload] = payload
        }
    }
    Audit.insert {
        it[Audit.bookingId] = bookingId
        it[Audit.who] = who
        it[Audit.what] = what
    }
    notifyBranch(branchId, payload)
}
