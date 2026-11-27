package booking

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import java.time.LocalDate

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
class BranchTx internal constructor(
    val branchId: Long,
    private val mode: LockMode,
    internal val sent: MutableList<String> = mutableListOf(),
) {
    /** The local days whose free times this transaction changed, filled by [record]. */
    internal val touchedDays = mutableSetOf<LocalDate>()

    /** Refuses a schedule write under a shared lock. */
    internal fun requireExclusive() = check(mode == LockMode.EXCLUSIVE) {
        "schedule writes need the exclusive branch lock"
    }
}

/**
 * The only place that locks a branch row. Rolls back if [block] throws.
 *
 * After a commit: [Db.afterCommit] first (the shared cache and the event channel), then [Db.onBranchCommit] (this
 * process's cache), so no reader of this process refills from a shared entry that is about to be deleted.
 * The days are those the change touched; null (a schedule write) means the whole branch.
 */
fun <T> Db.inBranchTx(branchId: Long, mode: LockMode, block: BranchTx.() -> T): T {
    val sent = mutableListOf<String>()
    val (result, days) = txIn(branchId, mode, sent, block)
    if (sent.isNotEmpty()) afterCommit(branchId, sent, days)
    onBranchCommit.forEach { hook -> hook(branchId, days) }
    return result
}

private fun <T> Db.txIn(
    branchId: Long,
    mode: LockMode,
    sent: MutableList<String>,
    block: BranchTx.() -> T,
): Pair<T, Set<LocalDate>?> = tx {
    val missing = Branches.select(Branches.id).where { Branches.id eq branchId }.forUpdate(mode.option).empty()
    if (missing) throw ApiError.notFound("branch")
    val branchTx = BranchTx(branchId, mode, sent)
    val result = branchTx.block()
    if (mode == LockMode.EXCLUSIVE) {
        // Schedule writes change free times without a booking, so they notify too (delivered on commit).
        val payload = """{"branchId":$branchId,"event":"SCHEDULE"}"""
        notifyBranch(branchId, payload)
        sent += payload
        result to null
    } else {
        result to branchTx.touchedDays
    }
}

// NOTIFY has no DSL form; pg_notify takes the channel and payload as parameters.
private fun notifyBranch(branchId: Long, payload: String) {
    val text = TextColumnType()
    TransactionManager.current().exec("SELECT pg_notify(?, ?)", listOf(text to "branch_$branchId", text to payload))
}

/**
 * Mail (when [mail]), audit and NOTIFY for one change, in the change's own transaction.
 * [days] are the branch-local dates whose free times the change affects (two for a reschedule).
 */
internal fun BranchTx.record(
    bookingId: Long,
    what: String,
    version: Int,
    who: String,
    days: Collection<LocalDate>,
    mail: Boolean = true,
) {
    touchedDays.addAll(days)
    val payload = buildJsonObject {
        put("bookingId", bookingId)
        put("branchId", branchId)
        put("event", what)
        put("version", version)
        putJsonArray("days") { days.forEach { add(it.toString()) } }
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
    sent += payload
}
