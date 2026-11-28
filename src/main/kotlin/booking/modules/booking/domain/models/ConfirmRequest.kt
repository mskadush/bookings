package booking.modules.booking.domain.models

import booking.models.AppointmentTypeId
import booking.models.BranchId
import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable
import za.skadush.framework.models.InstantIsoSerializer
import java.time.Instant

/** What the customer asks for: the advisor is chosen by the server. */
@Serializable
class ConfirmRequest(
    val branchId: BranchId,
    val typeId: AppointmentTypeId,
    @Serializable(with = InstantIsoSerializer::class) val start: Instant,
) {
    init {
        requireValidDomain(serializer(), this)
    }
}
