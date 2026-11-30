package booking.modules.booking.domain.models

import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable

/** Everything free-time needs for one branch and skill over a window: the opening spans and the advisors. */
@Serializable
class WindowData(
    val rules: Rules,
    val openings: List<Span>,
    val advisors: List<AdvisorDay>,
) {
    init {
        requireValidDomain(serializer(), this)
    }
}
