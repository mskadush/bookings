@file:UseSerializers(UuidSerializer::class)

package booking.models

import booking.UuidSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.util.UUID

/** One branch the caller works at today, with the role the assignment gives. */
@Serializable
class Assignment(val branchId: UUID, val role: String)
