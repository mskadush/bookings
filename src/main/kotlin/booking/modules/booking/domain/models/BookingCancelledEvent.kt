package booking.modules.booking.domain.models

import booking.models.BookingId

/** A booking was cancelled by the customer, staff or the reassign sweep. */
class BookingCancelledEvent(bookingId: BookingId, version: Int, who: String) :
    BookingEvent(bookingId, version, who, "CANCELLED", true)
