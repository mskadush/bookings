package booking.modules.booking.outbound.persistence

import booking.models.Booking
import booking.modules.booking.outbound.persistence.models.AppointmentTypes
import booking.modules.booking.outbound.persistence.models.BookingRow
import booking.modules.booking.outbound.persistence.models.Bookings
import booking.modules.booking.outbound.persistence.models.Customers
import booking.platform.infrastructure.ktor.ApiError
import booking.platform.infrastructure.persistence.Db
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.select
import java.util.UUID

internal fun ResultRow.booking() = Booking(
    this[Bookings.id], this[Bookings.branchId], this[Bookings.advisorId], this[Bookings.typeId],
    "${this[Bookings.period].start}", "${this[Bookings.period].end}", "${this[Bookings.localDate]}",
    this[Bookings.status], this[Bookings.version],
)

// A booking with the skill its type needs and the customer who owns it.
internal val BOOKING_ROWS = Bookings.join(AppointmentTypes, JoinType.INNER, Bookings.typeId, AppointmentTypes.id)
    .join(Customers, JoinType.INNER, Bookings.customerId, Customers.id)

// Locks only the booking row, not the type or the customer.
internal val LOCK_BOOKING = ForUpdateOption.PostgreSQL.ForUpdate(null, Bookings)

internal fun ResultRow.row() = BookingRow(
    booking(), this[Bookings.period], this[Bookings.localDate], this[AppointmentTypes.skillId],
    this[Customers.externalSubject],
)

/** The branch of a booking. It never changes, so it is read before the branch lock is taken. */
fun Db.branchOf(bookingId: UUID): UUID = tx {
    Bookings.select(Bookings.branchId).where { Bookings.id eq bookingId }.firstOrNull()?.get(Bookings.branchId)
} ?: throw ApiError.notFound("booking")
