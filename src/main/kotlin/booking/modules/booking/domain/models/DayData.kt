package booking.modules.booking.domain.models

import java.time.LocalDate
import java.time.ZoneId

/** Everything free-time needs for one branch, skill and local day. */
class DayData(
    val zone: ZoneId,
    val day: LocalDate,
    val rules: Rules,
    val hours: Hours?,
    val closures: List<Span>,
    val advisors: List<AdvisorDay>,
)
