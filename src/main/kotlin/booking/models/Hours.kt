package booking.models

import java.time.LocalTime

/** Opening hours in branch-local time. */
data class Hours(val open: LocalTime, val close: LocalTime) {
    init {
        require(close > open) { "close must be after open" }
    }
}
