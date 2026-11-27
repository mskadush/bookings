package booking.modules.booking.outbound.persistence

import booking.models.Booking

/** What writing a booking into an advisor's slot came to. */
internal sealed class SlotResult {
    /** The row was written. */
    class Booked(val booking: Booking) : SlotResult()

    /** The advisor already has a booking at that time: try the next advisor. */
    object Taken : SlotResult()

    /** The customer already has a booking that day. */
    class DayTaken(val cause: Throwable) : SlotResult()
}
