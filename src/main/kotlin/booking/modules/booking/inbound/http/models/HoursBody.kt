package booking.modules.booking.inbound.http.models

import booking.platform.infrastructure.ktor.LocalTimeSerializer
import kotlinx.serialization.Serializable
import java.time.LocalTime

/** Opening hours of one weekday, as local `HH:mm`. */
@Serializable
class HoursBody(
    @Serializable(with = LocalTimeSerializer::class) val open: LocalTime,
    @Serializable(with = LocalTimeSerializer::class) val close: LocalTime,
) {
    init {
        require(close > open) { "close must be after open" }
    }
}
