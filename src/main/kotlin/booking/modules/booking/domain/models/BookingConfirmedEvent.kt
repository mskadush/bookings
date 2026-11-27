package booking.modules.booking.domain.models

import booking.models.BookingId

/** A booking was made. */
class BookingConfirmedEvent(bookingId: BookingId, version: Int, who: String) :
    BookingEvent(bookingId, version, who, "CONFIRMED", true)
