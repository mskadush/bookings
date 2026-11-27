package booking.modules.booking.inbound.http.models

import kotlinx.serialization.Serializable
import za.skadush.framework.models.InstantIsoSerializer
import java.time.Instant

/** A new start time for a booking. */
@Serializable
class RescheduleBody(val version: Int, @Serializable(with = InstantIsoSerializer::class) val start: Instant) {
    init {
        require(version >= 0) { "version must not be negative" }
    }
}
