@file:UseSerializers(UuidSerializer::class)

package booking.modules.booking.inbound.http.resources

import booking.UuidSerializer
import io.ktor.resources.Resource
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import za.skadush.framework.models.LocalDateIsoSerializer
import java.time.LocalDate
import java.util.UUID

/** `GET /types`. */
@Serializable
@Resource("/types")
class TypesResource(val page: Int? = null, val size: Int? = null)

/** `GET /branches?skill=`: the branches with an active advisor who holds the skill. */
@Serializable
@Resource("/branches")
class BranchesResource(val skill: UUID, val page: Int? = null, val size: Int? = null)

/** `GET /branches/{branch}/free?type=&day=`. */
@Serializable
@Resource("/branches/{branch}/free")
class FreeTimesResource(
    val branch: UUID,
    val type: UUID,
    @Serializable(with = LocalDateIsoSerializer::class) val day: LocalDate,
)

/** `POST /bookings`. */
@Serializable
@Resource("/bookings")
class ConfirmResource

/** `POST /bookings/{booking}/cancel`. */
@Serializable
@Resource("/bookings/{booking}/cancel")
class CancelResource(val booking: UUID)

/** `POST /bookings/{booking}/reschedule`. */
@Serializable
@Resource("/bookings/{booking}/reschedule")
class RescheduleResource(val booking: UUID)
