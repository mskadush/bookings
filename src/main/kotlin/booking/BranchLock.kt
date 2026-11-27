package booking

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.sql.Connection

/** How a transaction holds the branch row. */
enum class LockMode(val clause: String) {
    /** Schedule writes: waits for every confirm in flight. */
    EXCLUSIVE("FOR UPDATE"),

    /** Confirm: many at once, blocked while a schedule write is open. */
    SHARED("FOR SHARE"),
}

/**
 * A transaction that already holds its branch lock.
 *
 * Only [inBranchTx] builds one, so no write path can skip the lock.
 */
class BranchTx internal constructor(
    val conn: Connection,
    val branchId: Long,
    private val mode: LockMode,
    internal val sent: MutableList<String> = mutableListOf(),
) {
    /** The connection for schedule writes. Refuses a shared lock. */
    val writeConn: Connection
        get() = conn.also { check(mode == LockMode.EXCLUSIVE) { "schedule writes need the exclusive branch lock" } }
}

/** The only place that locks a branch row. Rolls back if [block] throws. */
fun <T> Db.inBranchTx(branchId: Long, mode: LockMode, block: BranchTx.() -> T): T {
    val sent = mutableListOf<String>()
    val result = tx { c ->
        val found = c.query("SELECT id FROM branch WHERE id = ? ${mode.clause}", branchId) { it.getLong(1) }
        if (found.isEmpty()) throw ApiError.notFound("branch")
        BranchTx(c, branchId, mode, sent).block()
    }
    // Only after the commit: a rolled-back change must reach no cache and no stream.
    if (sent.isNotEmpty()) afterCommit(branchId, sent)
    return result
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
        conn.update(
            "INSERT INTO outbox (booking_id, event, version, payload) VALUES (?, ?, ?, ?::jsonb)",
            bookingId, what, version, payload,
        )
    }
    conn.update("INSERT INTO audit (booking_id, who, what) VALUES (?, ?, ?)", bookingId, who, what)
    conn.query("SELECT pg_notify(?, ?)", "branch_$branchId", payload) { it.getString(1) }
    sent += payload
}
