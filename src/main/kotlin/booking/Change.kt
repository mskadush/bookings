package booking

import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.Instant
import java.time.LocalDate

private const val NEARBY = 5

// A booking with the skill its type needs and the customer who owns it.
internal val BOOKING_ROWS = Bookings.join(AppointmentTypes, JoinType.INNER, Bookings.typeId, AppointmentTypes.id)
    .join(Customers, JoinType.INNER, Bookings.customerId, Customers.id)

// Locks only the booking row, not the type or the customer.
internal val LOCK_BOOKING = ForUpdateOption.PostgreSQL.ForUpdate(null, Bookings)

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
    /** Matches this row only while its version is still the one read. */
    fun versionIs(): Op<Boolean> = (Bookings.id eq view.id) and (Bookings.version eq view.version)

    /** The booking after a move: one version up. */
    fun moved(advisorId: Long, to: Target) = BookingView(
        view.id, view.branchId, advisorId, view.typeId, "${to.slot.start}", "${to.slot.end}", "${to.day}",
        view.status, view.version + 1,
    )
}

internal fun ResultRow.row() = Row(
    booking(), this[Bookings.period], this[Bookings.localDate], this[AppointmentTypes.skillId],
    this[Customers.externalSubject],
)

/** The branch of a booking. It never changes, so it is read before the branch lock is taken. */
fun Db.branchOf(bookingId: Long): Long = tx {
    Bookings.select(Bookings.branchId).where { Bookings.id eq bookingId }.firstOrNull()?.get(Bookings.branchId)
} ?: throw ApiError.notFound("booking")

private fun stale() = ApiError(HttpStatusCode.Conflict, "stale_version")

// Branch lock first (the caller), then the booking row. A stale version is re-read by the client, never retried.
private fun BranchTx.lockRow(id: Long, version: Int, actor: Actor): Row {
    val row = BOOKING_ROWS.selectAll()
        .where { (Bookings.id eq id) and (Bookings.branchId eq branchId) }
        .forUpdate(LOCK_BOOKING)
        .firstOrNull()?.row()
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
    val rows = Bookings.update({ row.versionIs() }) {
        it[Bookings.status] = status
        it[version] = next
    }
    if (rows == 0) throw stale()
    record(row.view.id, status, next, who, listOf(row.day), mail)
    return BookingView(
        row.view.id, branchId, row.view.advisorId, row.view.typeId, row.view.start, row.view.end,
        row.view.localDate, status, next,
    )
}

// A savepoint lets the next advisor be tried after a clash aborts the statement.
private fun tryUpdate(row: Row, advisorId: Long, to: Target): BookingView? = try {
    val rows = attempt {
        Bookings.update({ row.versionIs() }) {
            it[Bookings.advisorId] = advisorId
            it[period] = to.slot
            it[localDate] = to.day
            it[version] = row.view.version + 1
        }
    }
    check(rows == 1) { "booking changed under its row lock" }
    row.moved(advisorId, to)
} catch (e: ExposedSQLException) {
    when (e.violation) {
        Violation.OVERLAP -> null
        Violation.UNIQUE -> throw conflict("one_booking_per_day", cause = e)
        else -> throw e
    }
}

/** Gives the booking the first of [advisors] whose slot the exclusion constraint accepts. */
internal fun BranchTx.moveTo(row: Row, to: Target, advisors: List<Long>, event: String, who: String) =
    advisors.firstNotNullOfOrNull { tryUpdate(row, it, to) }
        ?.also { record(row.view.id, event, it.version, who, listOf(row.day, to.day)) }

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
        val branch = branchInfo(branchId)
        val slot = Span(start, start.plus(duration))
        val day = loadDay(branchId, row.skillId, branch, start.atZone(branch.zone).toLocalDate())
        val now = clock.instant()
        day.rejection(slot, now)?.let { throw ApiError(HttpStatusCode.UnprocessableEntity, it) }
        val advisors = day.ignoringBookings().freeAdvisors(slot).sortedBy { it != row.view.advisorId }
        moveTo(row, Target(slot, day.day), advisors, "RESCHEDULED", actor.label)
            ?: throw conflict("slot_taken", day.freeStarts(duration, now).nearest(start, NEARBY))
    }
