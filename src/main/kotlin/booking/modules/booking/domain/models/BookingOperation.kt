package booking.modules.booking.domain.models

import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import za.skadush.framework.authz.Permission
import za.skadush.framework.validation.NotBlank

/** One route of the API. [permission] is what a staff caller must hold on the branch; null needs none. */
@Serializable
class BookingOperation(@NotBlank val id: String, @Transient val permission: Permission? = null) {
    init {
        requireValidDomain(serializer(), this)
    }
}
