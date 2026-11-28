package booking.modules.booking.domain.models

import booking.platform.infrastructure.ktor.ZoneIdSerializer
import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable
import za.skadush.framework.models.LocalDateIsoSerializer
import java.time.LocalDate
import java.time.ZoneId

/** Everything free-time needs for one branch, skill and local day. */
@Serializable
class DayData(
    @Serializable(with = ZoneIdSerializer::class) val zone: ZoneId,
    @Serializable(with = LocalDateIsoSerializer::class) val day: LocalDate,
    val rules: Rules,
    val hours: Hours?,
    val closures: List<Span>,
    val advisors: List<AdvisorDay>,
) {
    init {
        requireValidDomain(serializer(), this)
    }
}
