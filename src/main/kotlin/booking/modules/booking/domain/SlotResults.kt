package booking.modules.booking.domain

import booking.models.AdvisorId
import booking.models.Booking
import booking.modules.booking.outbound.persistence.SlotResult
import io.ktor.http.HttpStatusCode
import za.skadush.framework.models.ModulithException
/** The first advisor of [advisors] whose slot [write] gets, or null when every one is taken. */
fun firstBooked(advisors: List<AdvisorId>, write: (AdvisorId) -> SlotResult): Booking? {
    for (advisor in advisors) {
        when (val result = write(advisor)) {
            is SlotResult.Booked -> return result.booking
            SlotResult.Taken -> Unit
            is SlotResult.DayTaken -> throw ModulithException(
                statusCode = HttpStatusCode.Conflict,
                errorCode = "one_booking_per_day",
                displayMessage = "You already have a booking that day.",
                message = "Customer already holds a live booking on this local day, caught by the unique index",
            ).apply { initCause(result.cause) }
        }
    }
    return null
}
