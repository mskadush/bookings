@file:UseSerializers(UuidSerializer::class)

package booking.modules.booking.inbound.http.resources

import booking.UuidSerializer
import io.ktor.resources.Resource
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import za.skadush.framework.http.InstantParam
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** `GET /types`. */
@Serializable
@Resource("/types")
class TypesResource(val page: Int? = null, val size: Int? = null)

/** `GET /branches?skill=`: the branches with an active advisor who holds the skill. */
@Serializable
@Resource("/branches")
class BranchesResource(val skill: UUID, val page: Int? = null, val size: Int? = null)

/** `GET /branches/{branch}/free?type=&from=&to=`: the free start times in a window of at most 31 days. */
@Serializable
@Resource("/branches/{branch}/free")
class FreeTimesResource(
    val branch: UUID,
    val type: UUID,
    @Serializable(with = InstantParam::class) val from: Instant,
    @Serializable(with = InstantParam::class) val to: Instant,
) {
    init {
        require(from < to) { "from must be before to" }
        require(Duration.between(from, to) <= MAX_FREE_WINDOW) { "window is longer than 31 days" }
    }
}

private val MAX_FREE_WINDOW: Duration = Duration.ofDays(31)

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
