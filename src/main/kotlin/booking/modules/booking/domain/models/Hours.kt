package booking.modules.booking.domain.models

import java.time.LocalTime

/** Opening hours in branch-local time. */
class Hours(val open: LocalTime, val close: LocalTime) {
    init {
        require(close > open) { "close must be after open" }
    }
}
