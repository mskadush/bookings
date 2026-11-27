package booking

import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable
import java.sql.SQLException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime

private const val EXCLUSION_VIOLATION = "23P01"
private const val UNIQUE_VIOLATION = "23505"
private const val SHORTEST_MINUTES = 30L
private const val LOOKAHEAD_DAYS = 3L

private const val INSERT_HELD = """
    INSERT INTO booking (customer_id, advisor_id, branch_id, type_id, period, local_date, status, hold_expires_at)
    VALUES (?, ?, ?, ?, tstzrange(?, ?, '[)'), ?, 'HELD', ?) RETURNING id"""
private const val EXPIRED_HELD = """
    UPDATE booking SET status = 'CANCELLED', hold_expires_at = NULL, version = version + 1
    WHERE id IN (
        SELECT id FROM booking WHERE branch_id = ? AND status = 'HELD' AND hold_expires_at <= ? ORDER BY id FOR UPDATE)
    RETURNING id, version"""

/** What a waiting customer wants: a type of appointment on a local day. The server picks the time. */
data class Want(val typeId: Long, val day: LocalDate)

/** A short hold on a slot for a waiting-room admit, until [expiresAt]. */
@Serializable
data class Admission(val bookingId: Long, val version: Int, val expiresAt: String)

/** The customer row for a login, created on first sight. Waiting-room joins need it before any booking exists. */
fun Db.ensureCustomer(who: Caller) = read { c ->
    c.update(
        "INSERT INTO customer (external_subject, email) VALUES (?, ?) ON CONFLICT (external_subject) DO NOTHING",
        who.subject, who.email,
    )
}

/**
 * Gives the customer the earliest free time of [want], as a HELD booking until [clock] plus [ttl].
 *
 * Same lock order and same constraints as a confirm: the exclusion constraint and the one-per-day index decide, so
 * however many admits run at once, no more HELD rows exist than there are free advisor times. Returns null when
 * nothing is free; throws 409 `one_booking_per_day` when the customer already has a booking that day.
 */
fun Db.hold(clock: Clock, ttl: Duration, branchId: Long, subject: String, want: Want): Admission? =
    inBranchTx(branchId, LockMode.SHARED) {
        val type = conn.appointmentType(want.typeId)
        val customerId = conn.query("SELECT id FROM customer WHERE external_subject = ? FOR UPDATE", subject) {
            it.getLong(1)
        }.firstOrNull() ?: throw ApiError.notFound("customer")
        val branch = conn.branchInfo(branchId)
        val day = conn.loadDay(branchId, type.skillId, branch, want.day)
        val now = clock.instant()
        val length = Duration.ofMinutes(type.durationMinutes.toLong())
        val expires = now.plus(ttl)
        day.freeStarts(length, now).firstNotNullOfOrNull { start ->
            val slot = Span(start, start.plus(length))
            day.freeAdvisors(slot).firstNotNullOfOrNull { tryHold(customerId, it, type.id, slot, day.day, expires) }
        }?.also { record(it.bookingId, "HELD", it.version, "customer:$customerId", mail = false) }
    }

// A savepoint lets the next advisor be tried after a clash aborts the statement.
private fun BranchTx.tryHold(
    customerId: Long,
    advisorId: Long,
    typeId: Long,
    slot: Span,
    day: LocalDate,
    expires: Instant,
): Admission? {
    val savepoint = conn.setSavepoint()
    return try {
        val id = conn.query(
            INSERT_HELD, customerId, advisorId, branchId, typeId, slot.start, slot.end, day, expires,
        ) { it.getLong("id") }.single()
        conn.releaseSavepoint(savepoint)
        Admission(id, 1, "$expires")
    } catch (e: SQLException) {
        conn.rollback(savepoint)
        when (e.sqlState) {
            EXCLUSION_VIOLATION -> null
            UNIQUE_VIOLATION -> throw conflict("one_booking_per_day", cause = e)
            else -> throw e
        }
    }
}

/**
 * HELD to CONFIRMED, for the customer the hold was made for. Mail, audit and NOTIFY as for any confirm.
 *
 * Refused with 409: `stale_version`, `not_held` (already swept or confirmed), `hold_expired` (past its time even if
 * the sweeper has not run yet), `hold_lost` (a closure or leave took the advisor's time since).
 */
fun Db.confirmHold(clock: Clock, id: Long, version: Int, subject: String): BookingView =
    inBranchTx(branchOf(id), LockMode.SHARED) {
        val row = conn.query("$ROW_SQL WHERE b.id = ? AND b.branch_id = ? FOR UPDATE OF b", id, branchId) { it.row() }
            .firstOrNull()?.takeIf { it.subject == subject } ?: throw ApiError.notFound("booking")
        val expires = conn.query("SELECT hold_expires_at FROM booking WHERE id = ?", id) {
            it.getObject(1, OffsetDateTime::class.java)?.toInstant()
        }.single()
        val refusal = when {
            row.view.version != version -> "stale_version"
            row.view.status != "HELD" -> "not_held"
            expires == null || expires <= clock.instant() -> "hold_expired"
            else -> null
        }
        if (refusal != null) throw ApiError(HttpStatusCode.Conflict, refusal)
        val day = conn.loadDay(branchId, row.skillId, conn.branchInfo(branchId), row.day)
        if (row.view.advisorId !in day.ignoringBookings().freeAdvisors(row.slot)) {
            throw ApiError(HttpStatusCode.Conflict, "hold_lost")
        }
        val next = version + 1
        val rows = conn.update(
            "UPDATE booking SET status = 'CONFIRMED', hold_expires_at = NULL, version = version + 1 " +
                "WHERE id = ? AND version = ?",
            id, version,
        )
        check(rows == 1) { "hold changed under its row lock" }
        record(id, "CONFIRMED", next, "customer:${row.subject}")
        row.view.copy(status = "CONFIRMED", version = next)
    }

/**
 * Flips every hold that expired at or before [now] to CANCELLED, freeing its time. Returns how many.
 *
 * The UPDATE locks the rows it flips, so two sweepers (one per outbox worker) never flip the same hold twice, and a
 * confirm racing the sweep either wins the row lock (then the hold is no longer expired for the sweep) or loses it.
 * No mail: the customer never confirmed.
 */
fun Db.sweepExpiredHolds(now: Instant): Int {
    val branches = read { c ->
        c.query("SELECT DISTINCT branch_id FROM booking WHERE status = 'HELD' AND hold_expires_at <= ?", now) {
            it.getLong(1)
        }
    }
    return branches.sumOf { branch ->
        inBranchTx(branch, LockMode.SHARED) {
            val flipped = conn.query(EXPIRED_HELD, branch, now) { it.getLong("id") to it.getInt("version") }
            flipped.forEach { (id, version) -> record(id, "CANCELLED", version, "system:hold-sweeper", mail = false) }
            flipped.size
        }
    }
}

/**
 * Free (advisor, 30-minute start) pairs of the branch over the next days: the "free slots" the waiting room is
 * measured against. A 30-minute start is the finest grain, so a longer type needs fewer.
 */
fun Db.freeSlots(clock: Clock, branchId: Long): Long = read { c ->
    val branch = c.branchInfo(branchId)
    val now = clock.instant()
    val today = now.atZone(branch.zone).toLocalDate()
    val skills = c.query(
        "SELECT DISTINCT k.skill_id FROM advisor a JOIN advisor_skill k ON k.advisor_id = a.id " +
            "WHERE a.branch_id = ? AND a.active",
        branchId,
    ) { it.getLong(1) }
    val length = Duration.ofMinutes(SHORTEST_MINUTES)
    skills.sumOf { skill ->
        (0 until LOOKAHEAD_DAYS).sumOf { offset ->
            val day = c.loadDay(branchId, skill, branch, today.plusDays(offset))
            day.freeStarts(length, now).sumOf { day.freeAdvisors(Span(it, it.plus(length))).size.toLong() }
        }
    }
}
