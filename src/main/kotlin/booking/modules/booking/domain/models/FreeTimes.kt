package booking.modules.booking.domain.models

import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable
import za.skadush.framework.models.InstantIsoSerializer
import java.time.Instant

/** The bookable start times of a window. */
@Serializable
class FreeTimes(
    val starts: List<@Serializable(with = InstantIsoSerializer::class) Instant>,
) {
    init {
        requireValidDomain(serializer(), this)
    }
}
