package booking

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
class BranchTx internal constructor(val conn: Connection, val branchId: Long, private val mode: LockMode) {
    /** The connection for schedule writes. Refuses a shared lock. */
    val writeConn: Connection
        get() = conn.also { check(mode == LockMode.EXCLUSIVE) { "schedule writes need the exclusive branch lock" } }
}

/** The only place that locks a branch row. Rolls back if [block] throws. */
fun <T> Db.inBranchTx(branchId: Long, mode: LockMode, block: BranchTx.() -> T): T = tx { c ->
    val found = c.query("SELECT id FROM branch WHERE id = ? ${mode.clause}", branchId) { it.getLong(1) }
    if (found.isEmpty()) throw ApiError.notFound("branch")
    BranchTx(c, branchId, mode).block()
}
