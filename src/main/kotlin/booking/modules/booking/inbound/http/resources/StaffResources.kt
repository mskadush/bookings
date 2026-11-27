@file:UseSerializers(UuidSerializer::class)

package booking.modules.booking.inbound.http.resources

import booking.UuidSerializer
import io.ktor.resources.Resource
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import za.skadush.framework.http.InstantParam
import za.skadush.framework.models.LocalDateIsoSerializer
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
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

/** `GET /staff/branches/{branch}/calendar`: the bookings of [day], else of the branch's today. */
@Serializable
@Resource("/staff/branches/{branch}/calendar")
class CalendarResource(
    val branch: UUID,
    @Serializable(with = LocalDateIsoSerializer::class) val day: LocalDate? = null,
    val page: Int? = null,
    val size: Int? = null,
)

/** `GET /staff/branches/{branch}/events`: the live stream of the branch. */
@Serializable
@Resource("/staff/branches/{branch}/events")
class EventsResource(val branch: UUID)

/** `PUT /staff/branches/{branch}/opening-hours/{dow}`, [dow] 1 (Monday) to 7. */
@Serializable
@Resource("/staff/branches/{branch}/opening-hours/{dow}")
class HoursResource(val branch: UUID, val dow: Int) {
    init {
        require(dow in 1..DayOfWeek.entries.size) { "dow must be 1 to 7" }
    }

    val weekday: DayOfWeek get() = DayOfWeek.of(dow)
}

/** `GET /staff/branches/{branch}/closures?from=&to=`. */
@Serializable
@Resource("/staff/branches/{branch}/closures")
class ClosuresResource(
    val branch: UUID,
    @Serializable(with = InstantParam::class) val from: Instant,
    @Serializable(with = InstantParam::class) val to: Instant,
    val page: Int? = null,
    val size: Int? = null,
)

/** `POST /staff/branches/{branch}/closures`. */
@Serializable
@Resource("/staff/branches/{branch}/closures")
class ClosureCreateResource(val branch: UUID)

/** `DELETE /staff/branches/{branch}/closures/{closure}`. */
@Serializable
@Resource("/staff/branches/{branch}/closures/{closure}")
class ClosureResource(val branch: UUID, val closure: UUID)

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
