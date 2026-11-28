@file:UseSerializers(UuidSerializer::class)

package booking.modules.booking.inbound.http.resources

import booking.UuidSerializer
import io.ktor.resources.Resource
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import za.skadush.framework.http.InstantParam
import java.time.Instant
import java.util.UUID

/** `GET /staff/me`. */
@Serializable
@Resource("/staff/me")
class StaffMeResource(val page: Int? = null, val size: Int? = null)

/** `POST /staff/bookings/{booking}/cancel`. */
@Serializable
@Resource("/staff/bookings/{booking}/cancel")
class StaffCancelResource(val booking: UUID)

/** `POST /staff/bookings/{booking}/status`. */
@Serializable
@Resource("/staff/bookings/{booking}/status")
class StaffStatusResource(val booking: UUID)

/** `GET /staff/branches/{branch}/calendar?from=&to=`: the bookings that overlap the window. */
@Serializable
@Resource("/staff/branches/{branch}/calendar")
class CalendarResource(
    val branch: UUID,
    @Serializable(with = InstantParam::class) val from: Instant,
    @Serializable(with = InstantParam::class) val to: Instant,
    val page: Int? = null,
    val size: Int? = null,
)

/** `GET /staff/branches/{branch}/events`: the live stream of the branch. */
@Serializable
@Resource("/staff/branches/{branch}/events")
class EventsResource(val branch: UUID)

/** `PUT /staff/branches/{branch}/opening-hours`: replaces the spans inside the window the body covers. */
@Serializable
@Resource("/staff/branches/{branch}/opening-hours")
class HoursPutResource(val branch: UUID)

/** `GET /staff/branches/{branch}/opening-hours?from=&to=`: the spans that overlap the window. */
@Serializable
@Resource("/staff/branches/{branch}/opening-hours")
class HoursResource(
    val branch: UUID,
    @Serializable(with = InstantParam::class) val from: Instant,
    @Serializable(with = InstantParam::class) val to: Instant,
    val page: Int? = null,
    val size: Int? = null,
)

/** `GET /staff/branches/{branch}/advisors`. */
@Serializable
@Resource("/staff/branches/{branch}/advisors")
class AdvisorsResource(val branch: UUID, val page: Int? = null, val size: Int? = null)

/** `GET /staff/branches/{branch}/advisors/{advisor}/shifts?from=&to=`. */
@Serializable
@Resource("/staff/branches/{branch}/advisors/{advisor}/shifts")
class ShiftsResource(
    val branch: UUID,
    val advisor: UUID,
    @Serializable(with = InstantParam::class) val from: Instant,
    @Serializable(with = InstantParam::class) val to: Instant,
    val page: Int? = null,
    val size: Int? = null,
)

/** `POST /staff/branches/{branch}/advisors/{advisor}/shifts`. */
@Serializable
@Resource("/staff/branches/{branch}/advisors/{advisor}/shifts")
class ShiftCreateResource(val branch: UUID, val advisor: UUID)

/** `DELETE /staff/branches/{branch}/advisors/{advisor}/shifts/{shift}`. */
@Serializable
@Resource("/staff/branches/{branch}/advisors/{advisor}/shifts/{shift}")
class ShiftResource(val branch: UUID, val advisor: UUID, val shift: UUID)

/** `PUT` or `DELETE /staff/branches/{branch}/advisors/{advisor}/skills/{skill}`. */
@Serializable
@Resource("/staff/branches/{branch}/advisors/{advisor}/skills/{skill}")
class SkillResource(val branch: UUID, val advisor: UUID, val skill: UUID)

/** `PUT /staff/branches/{branch}/advisors/{advisor}/active`. */
@Serializable
@Resource("/staff/branches/{branch}/advisors/{advisor}/active")
class ActiveResource(val branch: UUID, val advisor: UUID)
