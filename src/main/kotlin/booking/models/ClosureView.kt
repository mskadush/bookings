@file:UseSerializers(UuidSerializer::class)

package booking.models

import booking.UuidSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.util.UUID

/** A closure as the schedule screen lists it. Times are UTC instants. */
@Serializable
class ClosureView(val id: UUID, val from: String, val to: String, val reason: String)
