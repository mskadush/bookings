@file:UseSerializers(UuidSerializer::class)

package booking.models

import booking.UuidSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.util.UUID

/** An advisor of the branch. [name] is the staff subject: the schema keeps no display name. */
@Serializable
class AdvisorView(val id: UUID, val name: String, val active: Boolean, val skills: List<UUID>)
