package booking.modules.booking.inbound.http.models

import kotlinx.serialization.Serializable
import za.skadush.framework.models.InstantIsoSerializer
import java.time.Instant

/** A closure of the branch, from the first closed instant up to the end. */
@Serializable
class ClosureBody(
    @Serializable(with = InstantIsoSerializer::class) val from: Instant,
    @Serializable(with = InstantIsoSerializer::class) val to: Instant,
    val reason: String = "",
) {
    init {
        require(from < to) { "from must be before to" }
    }
}
