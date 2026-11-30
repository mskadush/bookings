package booking.modules.booking.domain.models

import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable
import za.skadush.framework.config.JavaDurationSerializer
import za.skadush.framework.validation.Positive
import java.time.Duration

/** The bank's lead time and booking window. */
@Serializable
class Rules(@Positive val windowDays: Int, @Serializable(with = JavaDurationSerializer::class) val minLead: Duration) {
    init {
        requireValidDomain(serializer(), this)
    }
}
