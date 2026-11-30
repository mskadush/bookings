package booking.models

import kotlinx.serialization.Serializable

/** A bookable service: a duration and the skill it needs. */
@Serializable
class AppointmentType(val id: AppointmentTypeId, val name: String, val durationMinutes: Int, val skillId: SkillId)
