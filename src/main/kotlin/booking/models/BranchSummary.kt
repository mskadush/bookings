@file:UseSerializers(UuidSerializer::class)

package booking.models

import booking.UuidSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.util.UUID

/** A branch in the picker. */
@Serializable
data class BranchSummary(val id: UUID, val name: String)
