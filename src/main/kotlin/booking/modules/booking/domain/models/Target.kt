package booking.modules.booking.domain.models

import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable
import za.skadush.framework.models.LocalDateIsoSerializer
import java.time.LocalDate

/** Where a booking goes: a time and its branch-local date. */
@Serializable
class Target(val slot: Span, @Serializable(with = LocalDateIsoSerializer::class) val day: LocalDate) {
    init {
        requireValidDomain(serializer(), this)
    }
}
