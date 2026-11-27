@file:UseSerializers(UuidSerializer::class)

package booking.modules.booking.inbound.http.models

import booking.UuidSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.util.UUID

/** What the customer asks for: the advisor is chosen by the server. */
@Serializable
class ConfirmRequest(val branchId: UUID, val typeId: UUID, val start: String)
