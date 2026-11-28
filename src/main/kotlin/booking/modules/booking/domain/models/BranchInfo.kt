package booking.modules.booking.domain.models

import booking.platform.infrastructure.ktor.ZoneIdSerializer
import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable
import java.time.ZoneId

/** A branch's time zone and booking rules. */
@Serializable
class BranchInfo(@Serializable(with = ZoneIdSerializer::class) val zone: ZoneId, val rules: Rules) {
    init {
        requireValidDomain(serializer(), this)
    }
}
