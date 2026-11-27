package booking.modules.booking.domain.models

import booking.models.BookingId

/** A booking moved to a new time. */
class BookingRescheduledEvent(bookingId: BookingId, version: Int, who: String) :
    BookingEvent(bookingId, version, who, "RESCHEDULED", true)
