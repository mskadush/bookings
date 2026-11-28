package booking.modules.booking.domain

import booking.models.AdvisorId
import booking.models.Booking
import booking.modules.booking.outbound.persistence.SlotResult
// TODO: MS - Why do we need the internal keyword anywhere?
/** The first advisor of [advisors] whose slot [write] gets, or null when every one is taken. */
internal fun firstBooked(advisors: List<AdvisorId>, write: (AdvisorId) -> SlotResult): Booking? {
    for (advisor in advisors) {
        when (val result = write(advisor)) {
            is SlotResult.Booked -> return result.booking
            SlotResult.Taken -> Unit
            is SlotResult.DayTaken -> throw conflict("one_booking_per_day", cause = result.cause)
        }
    }
    return null
}
