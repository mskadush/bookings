package booking.modules.booking.domain.models

import booking.platform.infrastructure.ktor.LocalTimeSerializer
import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable
import java.time.LocalTime

/** Opening hours in branch-local time. */
@Serializable
class Hours(
    @Serializable(with = LocalTimeSerializer::class) val open: LocalTime,
    @Serializable(with = LocalTimeSerializer::class) val close: LocalTime,
) {
    init {
        requireValidDomain(serializer(), this)
        require(close > open) { "close must be after open" }
    }
}
