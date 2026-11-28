package booking.modules.booking.outbound.persistence

import booking.models.AdvisorId
import booking.models.AppointmentTypeId
import booking.models.Booking
import booking.models.BookingId
import booking.models.BranchId
import booking.models.CustomerId
import booking.models.SkillId
import booking.modules.booking.domain.models.Span
import booking.modules.booking.domain.models.Target
import booking.modules.booking.outbound.persistence.models.AppointmentTypes
import booking.modules.booking.outbound.persistence.models.BookingRow
import booking.modules.booking.outbound.persistence.models.Bookings
import booking.modules.booking.outbound.persistence.models.Customers
import booking.platform.infrastructure.persistence.Violation
import booking.platform.infrastructure.persistence.attempt
import booking.platform.infrastructure.persistence.columns.overlaps
import booking.platform.infrastructure.persistence.violation
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.insertReturning
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import za.skadush.framework.models.ModulithException
import java.time.LocalDate

fun ResultRow.booking() = Booking(
    BookingId(this[Bookings.id]),
    BranchId(this[Bookings.branchId]),
    AdvisorId(this[Bookings.advisorId]),
    AppointmentTypeId(this[Bookings.typeId]),
    "${this[Bookings.period].start}", "${this[Bookings.period].end}", "${this[Bookings.localDate]}",
    this[Bookings.status], this[Bookings.version],
)

// A booking with the skill its type needs and the customer who owns it.
val BOOKING_ROWS = Bookings.join(AppointmentTypes, JoinType.INNER, Bookings.typeId, AppointmentTypes.id)
    .join(Customers, JoinType.INNER, Bookings.customerId, Customers.id)

// Locks only the booking row, not the type or the customer.
val LOCK_BOOKING = ForUpdateOption.PostgreSQL.ForUpdate(null, Bookings)

fun ResultRow.row() = BookingRow(
    booking(), this[Bookings.period], this[Bookings.localDate], SkillId(this[AppointmentTypes.skillId]),
    this[Customers.externalSubject],
)

/** The branch of a booking. It never changes, so it is read before the branch lock is taken. */
fun ReadTx.branchOf(bookingId: BookingId): BranchId =
    Bookings.select(Bookings.branchId).where { Bookings.id eq bookingId.value }.firstOrNull()
        ?.let { BranchId(it[Bookings.branchId]) }
        ?: throw ModulithException(
            statusCode = HttpStatusCode.Conflict,
            errorCode = "booking_not_found",
            displayMessage = "That booking does not exist.",
            message = "Booking id matches no row when reading its branch",
        )

/** The booking of this branch, locked for the rest of the transaction, or null when there is none. */
fun BranchTx.lockedRow(id: BookingId): BookingRow? = BOOKING_ROWS.selectAll()
    .where { (Bookings.id eq id.value) and (Bookings.branchId eq branchId.value) }
    .forUpdate(LOCK_BOOKING)
    .firstOrNull()?.row()

/** The customer's booking on a local day that is not cancelled, if any. */
fun BranchTx.bookingOn(customerId: CustomerId, day: LocalDate): Booking? = Bookings.selectAll()
    .where {
        (Bookings.customerId eq customerId.value) and (Bookings.localDate eq day) and (Bookings.status neq "CANCELLED")
    }
    .firstOrNull()?.booking()

/**
 * One batch of at most [limit] CONFIRMED bookings of this branch that overlap [within], locked in id order, starting
 * after the booking [afterId] (null starts at the first). The next batch starts after the last row of this one.
 *
 * Narrow to one advisor with [advisorId] (null is every advisor).
 */
fun BranchTx.confirmedRows(advisorId: AdvisorId?, within: Span, afterId: BookingId?, limit: Int): List<BookingRow> {
    val anyAdvisor = if (advisorId == null) Op.TRUE else Bookings.advisorId eq advisorId.value
    val afterCursor = if (afterId == null) Op.TRUE else Bookings.id greater afterId.value
    return BOOKING_ROWS.selectAll()
        .where {
            (Bookings.branchId eq branchId.value) and (Bookings.status eq "CONFIRMED") and anyAdvisor and
                (Bookings.period overlaps within) and afterCursor
        }
        .orderBy(Bookings.id)
        .limit(limit)
        .forUpdate(LOCK_BOOKING)
        .map { it.row() }
}

/** Moves a CONFIRMED row to a new status and returns it. The caller publishes the event. */
fun BranchTx.setStatus(row: BookingRow, status: String): Booking {
    val next = row.view.version + 1
    val rows = Bookings.update({ row.versionIs() }) {
        it[Bookings.status] = status
        it[version] = next
    }
    if (rows == 0) {
        throw ModulithException(
            statusCode = HttpStatusCode.Conflict,
            errorCode = "stale_version",
            displayMessage = "The booking changed since you loaded it. Reload and try again.",
            message = "Status update matched no row at the expected version",
        )
    }
    return Booking(
        row.view.id, branchId, row.view.advisorId, row.view.typeId, row.view.start, row.view.end,
        row.view.localDate, status, next,
    )
}

// A savepoint lets the next advisor be tried after a clash aborts the statement.
private fun written(write: () -> Booking): SlotResult = try {
    SlotResult.Booked(write())
} catch (e: ExposedSQLException) {
    when (e.violation) {
        Violation.OVERLAP -> SlotResult.Taken
        Violation.UNIQUE -> SlotResult.DayTaken(e)
        else -> throw e
    }
}

/** Inserts a CONFIRMED booking for [advisorId], or says why the advisor or the customer's day is taken. */
fun BranchTx.insertBooking(
    customerId: CustomerId,
    advisorId: AdvisorId,
    typeId: AppointmentTypeId,
    slot: Span,
    day: LocalDate,
): SlotResult = written {
    val id = attempt {
        Bookings.insertReturning(listOf(Bookings.id)) {
            it[Bookings.customerId] = customerId.value
            it[Bookings.advisorId] = advisorId.value
            it[Bookings.branchId] = this@insertBooking.branchId.value
            it[Bookings.typeId] = typeId.value
            it[period] = slot
            it[localDate] = day
        }.single()[Bookings.id]
    }
    Booking(BookingId(id), branchId, advisorId, typeId, "${slot.start}", "${slot.end}", "$day", "CONFIRMED", 1)
}

/** Gives the booking to [advisorId] at [to], or says why that advisor or the customer's day is taken. */
fun BranchTx.moveBooking(row: BookingRow, advisorId: AdvisorId, to: Target): SlotResult = written {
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
}
