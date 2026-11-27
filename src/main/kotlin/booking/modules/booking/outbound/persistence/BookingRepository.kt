package booking.modules.booking.outbound.persistence

import booking.models.AdvisorId
import booking.models.AppointmentTypeId
import booking.models.Booking
import booking.models.BookingId
import booking.models.BranchId
import booking.models.SkillId
import booking.modules.booking.domain.models.Span
import booking.modules.booking.domain.models.Target
import booking.modules.booking.outbound.events.record
import booking.modules.booking.outbound.persistence.models.AppointmentTypes
import booking.modules.booking.outbound.persistence.models.BookingRow
import booking.modules.booking.outbound.persistence.models.Bookings
import booking.modules.booking.outbound.persistence.models.Customers
import booking.platform.infrastructure.ktor.conflict
import booking.platform.infrastructure.ktor.notFound
import booking.platform.infrastructure.persistence.Db
import booking.platform.infrastructure.persistence.Violation
import booking.platform.infrastructure.persistence.attempt
import booking.platform.infrastructure.persistence.columns.overlaps
import booking.platform.infrastructure.persistence.violation
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Instant

internal fun ResultRow.booking() = Booking(
    BookingId(this[Bookings.id]),
    BranchId(this[Bookings.branchId]),
    AdvisorId(this[Bookings.advisorId]),
    AppointmentTypeId(this[Bookings.typeId]),
    "${this[Bookings.period].start}", "${this[Bookings.period].end}", "${this[Bookings.localDate]}",
    this[Bookings.status], this[Bookings.version],
)

// A booking with the skill its type needs and the customer who owns it.
internal val BOOKING_ROWS = Bookings.join(AppointmentTypes, JoinType.INNER, Bookings.typeId, AppointmentTypes.id)
    .join(Customers, JoinType.INNER, Bookings.customerId, Customers.id)

// Locks only the booking row, not the type or the customer.
internal val LOCK_BOOKING = ForUpdateOption.PostgreSQL.ForUpdate(null, Bookings)

internal fun ResultRow.row() = BookingRow(
    booking(), this[Bookings.period], this[Bookings.localDate], SkillId(this[AppointmentTypes.skillId]),
    this[Customers.externalSubject],
)

/** The branch of a booking. It never changes, so it is read before the branch lock is taken. */
fun Db.branchOf(bookingId: BookingId): BranchId = tx {
    Bookings.select(Bookings.branchId).where { Bookings.id eq bookingId.value }.firstOrNull()?.get(Bookings.branchId)
}?.let { BranchId(it) } ?: throw notFound("booking")

/**
 * The CONFIRMED bookings of this branch that end after [after] and overlap [within], locked in id order.
 *
 * Narrow to one advisor with [advisorId] (null is every advisor).
 */
internal fun BranchTx.confirmedRows(advisorId: AdvisorId?, within: Span, after: Instant): List<BookingRow> {
    val anyAdvisor = if (advisorId == null) Op.TRUE else Bookings.advisorId eq advisorId.value
    return BOOKING_ROWS.selectAll()
        .where {
            (Bookings.branchId eq branchId.value) and (Bookings.status eq "CONFIRMED") and anyAdvisor and
                (Bookings.period overlaps within)
        }
        .orderBy(Bookings.id)
        .forUpdate(LOCK_BOOKING)
        .map { it.row() }
        .filter { it.slot.end > after }
}

/** Moves a CONFIRMED row to a new status. [mail] adds an outbox row; without it the change is audit only. */
internal fun BranchTx.setStatus(row: BookingRow, status: String, mail: Boolean, who: String): Booking {
    val next = row.view.version + 1
    val rows = Bookings.update({ row.versionIs() }) {
        it[Bookings.status] = status
        it[version] = next
    }
    if (rows == 0) throw conflict("stale_version")
    record(row.view.id, status, next, who, mail)
    return Booking(
        row.view.id, branchId, row.view.advisorId, row.view.typeId, row.view.start, row.view.end,
        row.view.localDate, status, next,
    )
}

// A savepoint lets the next advisor be tried after a clash aborts the statement.
private fun tryUpdate(row: BookingRow, advisorId: AdvisorId, to: Target): Booking? = try {
    val rows = attempt {
        Bookings.update({ row.versionIs() }) {
            it[Bookings.advisorId] = advisorId.value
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
internal fun BranchTx.moveTo(row: BookingRow, to: Target, advisors: List<AdvisorId>, event: String, who: String) =
    advisors.firstNotNullOfOrNull { tryUpdate(row, it, to) }
        ?.also { record(row.view.id, event, it.version, who) }
