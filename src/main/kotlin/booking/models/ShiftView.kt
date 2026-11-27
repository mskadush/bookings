@file:UseSerializers(UuidSerializer::class)

package booking.models

import booking.UuidSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.util.UUID

/** A shift or leave of one advisor. [kind] is SHIFT or LEAVE. */
@Serializable
class ShiftView(val id: UUID, val kind: String, val from: String, val to: String)
