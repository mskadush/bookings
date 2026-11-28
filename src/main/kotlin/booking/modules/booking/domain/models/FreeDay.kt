package booking.modules.booking.domain.models

import booking.platform.infrastructure.ktor.ZoneIdSerializer
import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable
import za.skadush.framework.models.InstantIsoSerializer
import java.time.Instant
import java.time.ZoneId

/** The bookable start times of one branch day, and the zone the branch keeps its day in. */
@Serializable
class FreeDay(
    @Serializable(with = ZoneIdSerializer::class) val zone: ZoneId,
    val starts: List<@Serializable(with = InstantIsoSerializer::class) Instant>,
) {
    init {
        requireValidDomain(serializer(), this)
    }
}
