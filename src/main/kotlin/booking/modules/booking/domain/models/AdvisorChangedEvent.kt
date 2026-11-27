package booking.modules.booking.domain.models

import booking.models.BookingId

/** A booking kept its time but moved to another advisor. */
class AdvisorChangedEvent(bookingId: BookingId, version: Int, who: String) :
    BookingEvent(bookingId, version, who, "ADVISOR_CHANGED", true)
