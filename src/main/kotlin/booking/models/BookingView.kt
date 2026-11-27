@file:UseSerializers(UuidSerializer::class)

package booking.models

import booking.UuidSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.util.UUID

/** A booking as the API shows it. Times are UTC instants. */
@Serializable
data class BookingView(
    val id: UUID,
    val branchId: UUID,
    val advisorId: UUID,
    val typeId: UUID,
    val start: String,
    val end: String,
    val localDate: String,
    val status: String,
    val version: Int,
)
