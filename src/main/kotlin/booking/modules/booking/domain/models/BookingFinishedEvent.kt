package booking.modules.booking.domain.models

import booking.models.BookingId
import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable
import za.skadush.framework.validation.NotBlank
import za.skadush.framework.validation.Pattern
import za.skadush.framework.validation.Positive

/** Staff closed a past booking as COMPLETED or NO_SHOW. The customer is not mailed. */
@Serializable
class BookingFinishedEvent(
    override val bookingId: BookingId,
    @Positive override val version: Int,
    @NotBlank override val who: String,
    @Pattern(regexp = "COMPLETED|NO_SHOW") val status: String,
) : BookingEvent() {
    override val name: String get() = status
    override val mail: Boolean get() = false

    init {
        requireValidDomain(serializer(), this)
    }
}
