@file:UseSerializers(UuidSerializer::class)

package booking.models

import booking.UuidSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.util.UUID

/** A bookable service: a duration and the skill it needs. */
@Serializable
data class AppointmentType(val id: UUID, val name: String, val durationMinutes: Int, val skillId: UUID)
