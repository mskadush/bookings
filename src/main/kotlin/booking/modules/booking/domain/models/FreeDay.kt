package booking.modules.booking.domain.models

import java.time.Instant
import java.time.ZoneId

/** The bookable start times of one branch day, and the zone the branch keeps its day in. */
class FreeDay(val zone: ZoneId, val starts: List<Instant>)
