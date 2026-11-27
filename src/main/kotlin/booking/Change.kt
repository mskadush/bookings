package booking

import io.ktor.http.HttpStatusCode
import java.sql.ResultSet
import java.sql.SQLException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime

private const val NEARBY = 5
private const val EXCLUSION_VIOLATION = "23P01"
private const val UNIQUE_VIOLATION = "23505"

internal const val ROW_SQL = """
    SELECT b.id, b.customer_id, b.advisor_id, b.branch_id, b.type_id, lower(b.period) AS lo, upper(b.period) AS hi,
           b.local_date, b.status, b.version, t.skill_id, c.external_subject
    FROM booking b JOIN appointment_type t ON t.id = b.type_id JOIN customer c ON c.id = b.customer_id"""

/** Who changed a booking: the audit label, and for a customer the subject that must own it. */
class Actor(val label: String, val customerSubject: String? = null) {
    companion object {
        val SYSTEM = Actor("system")
    }
}

/** Where a booking goes: a time and its branch-local date. */
internal class Target(val slot: Span, val day: LocalDate)

/** A booking row read under its lock. */
internal class Row(val view: BookingView, val slot: Span, val day: LocalDate, val skillId: Long, val subject: String) {
    /** The booking after a move: one version up. */
    fun moved(advisorId: Long, to: Target) = BookingView(
        view.id, view.branchId, advisorId, view.typeId, "${to.slot.start}", "${to.slot.end}", "${to.day}",
        view.status, view.version + 1,
    )
}

internal fun ResultSet.row(): Row {
    val lo = getObject("lo", OffsetDateTime::class.java).toInstant()
    val hi = getObject("hi", OffsetDateTime::class.java).toInstant()
    val day = getObject("local_date", LocalDate::class.java)
    return Row(booking(), Span(lo, hi), day, getLong("skill_id"), getString("external_subject"))
}

/** The branch of a booking. It never changes, so it is read before the branch lock is taken. */
fun Db.branchOf(bookingId: Long): Long =
    read { c -> c.query("SELECT branch_id FROM booking WHERE id = ?", bookingId) { it.getLong(1) } }
        .firstOrNull() ?: throw ApiError.notFound("booking")

private fun stale() = ApiError(HttpStatusCode.Conflict, "stale_version")

// Branch lock first (the caller), then the booking row. A stale version is re-read by the client, never retried.
private fun BranchTx.lockRow(id: Long, version: Int, actor: Actor): Row {
    val row = conn.query("$ROW_SQL WHERE b.id = ? AND b.branch_id = ? FOR UPDATE OF b", id, branchId) { it.row() }
        .firstOrNull()
    val refusal = when {
        row == null || (actor.customerSubject != null && actor.customerSubject != row.subject) ->
            ApiError.notFound("booking")
        row.view.version != version -> stale()
        row.view.status != "CONFIRMED" -> ApiError(HttpStatusCode.Conflict, "not_confirmed")
        else -> null
    }
    if (refusal != null || row == null) throw refusal ?: ApiError.notFound("booking")
    return row
}

/** Moves a CONFIRMED row to a new status. [mail] adds an outbox row; without it the change is audit only. */
internal fun BranchTx.setStatus(row: Row, status: String, mail: Boolean, who: String): BookingView {
    val next = row.view.version + 1
    val rows = conn.update(
        "UPDATE booking SET status = ?, version = version + 1 WHERE id = ? AND version = ?",
        status, row.view.id, row.view.version,
    )
    if (rows == 0) throw stale()
    record(row.view.id, status, next, who, mail)
    return BookingView(
        row.view.id, branchId, row.view.advisorId, row.view.typeId, row.view.start, row.view.end,
        row.view.localDate, status, next,
    )
}

// A savepoint lets the next advisor be tried after a clash aborts the statement.
private fun BranchTx.tryUpdate(row: Row, advisorId: Long, to: Target): BookingView? {
    val savepoint = conn.setSavepoint()
    return try {
        val rows = conn.update(
            "UPDATE booking SET advisor_id = ?, period = tstzrange(?, ?, '[)'), local_date = ?, " +
                "version = version + 1 WHERE id = ? AND version = ?",
            advisorId, to.slot.start, to.slot.end, to.day, row.view.id, row.view.version,
        )
        check(rows == 1) { "booking changed under its row lock" }
        conn.releaseSavepoint(savepoint)
        row.moved(advisorId, to)
    } catch (e: SQLException) {
        conn.rollback(savepoint)
        when (e.sqlState) {
            EXCLUSION_VIOLATION -> null
            UNIQUE_VIOLATION -> throw conflict("one_booking_per_day", cause = e)
            else -> throw e
        }
    }
}

/** Gives the booking the first of [advisors] whose slot the exclusion constraint accepts. */
internal fun BranchTx.moveTo(row: Row, to: Target, advisors: List<Long>, event: String, who: String) =
    advisors.firstNotNullOfOrNull { tryUpdate(row, it, to) }
        ?.also { record(row.view.id, event, it.version, who) }

/** Customer or staff cancels. The time frees at once. */
fun Db.cancel(id: Long, version: Int, actor: Actor): BookingView =
    inBranchTx(branchOf(id), LockMode.SHARED) { setStatus(lockRow(id, version, actor), "CANCELLED", true, actor.label) }

/** Staff close a past booking as COMPLETED or NO_SHOW. Both keep the time. */
fun Db.finish(clock: Clock, id: Long, version: Int, status: String, actor: Actor): BookingView {
    if (status != "COMPLETED" && status != "NO_SHOW") throw ApiError(HttpStatusCode.BadRequest, "bad_status")
    return inBranchTx(branchOf(id), LockMode.SHARED) {
        val row = lockRow(id, version, actor)
        if (row.slot.end > clock.instant()) throw ApiError(HttpStatusCode.UnprocessableEntity, "not_past")
        setStatus(row, status, false, actor.label)
    }
}

/** Moves the booking to [start], keeping its advisor when free. Same rules and 409 as a confirm. */
fun Db.reschedule(clock: Clock, id: Long, version: Int, start: Instant, actor: Actor): BookingView =
    inBranchTx(branchOf(id), LockMode.SHARED) {
        val row = lockRow(id, version, actor)
        val duration = row.slot.length()
        val branch = conn.branchInfo(branchId)
        val slot = Span(start, start.plus(duration))
        val day = conn.loadDay(branchId, row.skillId, branch, start.atZone(branch.zone).toLocalDate())
        val now = clock.instant()
        day.rejection(slot, now)?.let { throw ApiError(HttpStatusCode.UnprocessableEntity, it) }
        val advisors = day.ignoringBookings().freeAdvisors(slot).sortedBy { it != row.view.advisorId }
        moveTo(row, Target(slot, day.day), advisors, "RESCHEDULED", actor.label)
            ?: throw conflict("slot_taken", day.freeStarts(duration, now).nearest(start, NEARBY))
    }
