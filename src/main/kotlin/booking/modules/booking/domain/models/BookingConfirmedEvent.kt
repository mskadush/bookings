package booking.modules.booking.domain.models

import booking.models.BookingId
import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable
import za.skadush.framework.validation.NotBlank
import za.skadush.framework.validation.Positive

/** A booking was made. */
@Serializable
class BookingConfirmedEvent(
    override val bookingId: BookingId,
    @Positive override val version: Int,
    @NotBlank override val who: String,
) : BookingEvent() {
    override val name: String get() = "CONFIRMED"
    override val mail: Boolean get() = true

    init {
        requireValidDomain(serializer(), this)
    }
}
