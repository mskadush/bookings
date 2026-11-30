package booking.modules.booking.domain.models

import booking.models.BookingId

/** A change to a booking. [name] is the outbox and audit event; [mail] says whether the customer is told. */
sealed class BookingEvent {
    abstract val bookingId: BookingId
    abstract val version: Int
    abstract val who: String
    abstract val name: String
    abstract val mail: Boolean
}
