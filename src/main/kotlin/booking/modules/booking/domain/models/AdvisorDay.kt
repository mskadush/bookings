package booking.modules.booking.domain.models

import booking.models.AdvisorId
import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable

/** One advisor's working spans, leave and bookings for the window. */
@Serializable
class AdvisorDay(val id: AdvisorId, val shifts: List<Span>, val leave: List<Span>, val booked: List<Span>) {
    init {
        requireValidDomain(serializer(), this)
    }
}
