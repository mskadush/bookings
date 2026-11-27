package booking.modules.booking.domain.models

import java.time.Duration

/** The bank's lead time and booking window. */
class Rules(val windowDays: Int, val minLead: Duration)
