package booking.modules.booking.domain.models

import booking.models.BookingId

/** A change to a booking. [name] is the outbox and audit event; [mail] says whether the customer is told. */
sealed class BookingEvent(
    val bookingId: BookingId,
    val version: Int,
    val who: String,
    val name: String,
    val mail: Boolean,
)
