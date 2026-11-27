package booking.models

import java.time.ZoneId

/** A branch's time zone and booking rules. */
data class BranchInfo(val zone: ZoneId, val rules: Rules)
