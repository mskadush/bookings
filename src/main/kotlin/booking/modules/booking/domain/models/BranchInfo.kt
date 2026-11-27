package booking.modules.booking.domain.models

import java.time.ZoneId

/** A branch's time zone and booking rules. */
class BranchInfo(val zone: ZoneId, val rules: Rules)
