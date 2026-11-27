package booking.modules.booking.inbound.http.models

import kotlinx.serialization.Serializable

/** COMPLETED or NO_SHOW. */
@Serializable
class StatusBody(val version: Int, val status: String)
