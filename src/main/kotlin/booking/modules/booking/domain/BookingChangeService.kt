package booking.modules.booking.domain

import booking.models.Booking
import booking.modules.booking.domain.models.Actor
import booking.modules.booking.domain.models.Span
import booking.modules.booking.domain.models.Target
import booking.modules.booking.outbound.events.record
import booking.modules.booking.outbound.persistence.BOOKING_ROWS
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.LOCK_BOOKING
import booking.modules.booking.outbound.persistence.LockMode
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.branchOf
import booking.modules.booking.outbound.persistence.inBranchTx
import booking.modules.booking.outbound.persistence.loadDay
import booking.modules.booking.outbound.persistence.models.BookingRow
import booking.modules.booking.outbound.persistence.models.Bookings
import booking.modules.booking.outbound.persistence.row
import booking.platform.infrastructure.ktor.ApiError
import booking.platform.infrastructure.persistence.Db
import booking.platform.infrastructure.persistence.Violation
import booking.platform.infrastructure.persistence.attempt
import booking.platform.infrastructure.persistence.violation
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.Instant
import java.util.UUID

private const val NEARBY = 5

private fun stale() = ApiError(HttpStatusCode.Conflict, "stale_version")

// Branch lock first (the caller), then the booking row. A stale version is re-read by the client, never retried.
private fun BranchTx.lockRow(id: UUID, version: Int, actor: Actor): BookingRow {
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
internal fun BranchTx.setStatus(row: BookingRow, status: String, mail: Boolean, who: String): Booking {
    val next = row.view.version + 1
    val rows = Bookings.update({ row.versionIs() }) {
        it[Bookings.status] = status
        it[version] = next
    }
    if (rows == 0) throw stale()
    record(row.view.id, status, next, who, mail)
    return Booking(
        row.view.id, branchId, row.view.advisorId, row.view.typeId, row.view.start, row.view.end,
        row.view.localDate, status, next,
    )
}

// A savepoint lets the next advisor be tried after a clash aborts the statement.
private fun tryUpdate(row: BookingRow, advisorId: UUID, to: Target): Booking? = try {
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
internal fun BranchTx.moveTo(row: BookingRow, to: Target, advisors: List<UUID>, event: String, who: String) =
    advisors.firstNotNullOfOrNull { tryUpdate(row, it, to) }
        ?.also { record(row.view.id, event, it.version, who) }

/** Customer or staff cancels. The time frees at once. */
fun Db.cancel(id: UUID, version: Int, actor: Actor): Booking =
    inBranchTx(branchOf(id), LockMode.SHARED) { setStatus(lockRow(id, version, actor), "CANCELLED", true, actor.label) }

/** Staff close a past booking as COMPLETED or NO_SHOW. Both keep the time. */
fun Db.finish(clock: Clock, id: UUID, version: Int, status: String, actor: Actor): Booking {
    if (status != "COMPLETED" && status != "NO_SHOW") throw ApiError(HttpStatusCode.BadRequest, "bad_status")
    return inBranchTx(branchOf(id), LockMode.SHARED) {
        val row = lockRow(id, version, actor)
        if (row.slot.end > clock.instant()) throw ApiError(HttpStatusCode.UnprocessableEntity, "not_past")
        setStatus(row, status, false, actor.label)
    }
}

/** Moves the booking to [start], keeping its advisor when free. Same rules and 409 as a confirm. */
fun Db.reschedule(clock: Clock, id: UUID, version: Int, start: Instant, actor: Actor): Booking =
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
