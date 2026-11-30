package booking.models

import kotlinx.serialization.Serializable

/** An advisor of the branch. [name] is the staff subject: the schema keeps no display name. */
@Serializable
class Advisor(val id: AdvisorId, val name: String, val active: Boolean, val skills: List<SkillId>)
