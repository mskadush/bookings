package booking.models

import java.time.Duration

/** The bank's lead time and booking window. */
data class Rules(val windowDays: Int, val minLead: Duration)
