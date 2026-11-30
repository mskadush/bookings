package booking.modules.booking.domain.models

import booking.platform.infrastructure.ktor.ZoneIdSerializer
import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A branch's time zone and booking rules. The zone only decides which branch day an instant falls on. */
@Serializable
class BranchInfo(@Serializable(with = ZoneIdSerializer::class) val zone: ZoneId, val rules: Rules) {
    init {
        requireValidDomain(serializer(), this)
    }

    /** The branch-local day [at] falls on. */
    fun dayOf(at: Instant): LocalDate = at.atZone(zone).toLocalDate()

    /** The branch-local [day] as a UTC span: midnight to midnight, 23 or 25 hours on a clock-change day. */
    fun dayWindow(day: LocalDate) =
        Span(day.atStartOfDay(zone).toInstant(), day.plusDays(1).atStartOfDay(zone).toInstant())
}
