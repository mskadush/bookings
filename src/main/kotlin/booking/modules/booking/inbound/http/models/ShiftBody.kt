package booking.modules.booking.inbound.http.models

import booking.modules.booking.domain.models.ShiftKind
import kotlinx.serialization.Serializable
import za.skadush.framework.models.InstantIsoSerializer
import java.time.Instant

/** A shift or leave of one advisor. */
@Serializable
class ShiftBody(
    @Serializable(with = InstantIsoSerializer::class) val from: Instant,
    @Serializable(with = InstantIsoSerializer::class) val to: Instant,
    val kind: ShiftKind = ShiftKind.SHIFT,
) {
    init {
        require(from < to) { "from must be before to" }
    }
}
