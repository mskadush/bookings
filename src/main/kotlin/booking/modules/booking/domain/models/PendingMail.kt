package booking.modules.booking.domain.models

import booking.UuidSerializer
import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable
import za.skadush.framework.models.InstantIsoSerializer
import za.skadush.framework.validation.Email
import za.skadush.framework.validation.NotBlank
import za.skadush.framework.validation.PositiveOrZero
import java.time.Instant
import java.util.UUID

/** One claimed outbox row with what the mail needs: the booking, the event, the appointment start and the address. */
@Serializable
class PendingMail(
    @Serializable(with = UuidSerializer::class) val id: UUID,
    @Serializable(with = UuidSerializer::class) val bookingId: UUID,
    @NotBlank val event: String,
    @Serializable(with = InstantIsoSerializer::class) val start: Instant,
    @Email val email: String,
    @PositiveOrZero val attempts: Int,
) {
    init {
        requireValidDomain(serializer(), this)
    }
}
