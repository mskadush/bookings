@file:UseSerializers(UuidSerializer::class)

package booking.modules.booking.inbound.http.models

import booking.UuidSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.util.UUID

/** The id of a created row. */
@Serializable
class IdBody(val id: UUID)
