package booking.modules.booking.domain.models

import booking.models.BookingId

/** Staff closed a past booking as COMPLETED or NO_SHOW. The customer is not mailed. */
class BookingFinishedEvent(bookingId: BookingId, version: Int, who: String, status: String) :
    BookingEvent(bookingId, version, who, status, false)
