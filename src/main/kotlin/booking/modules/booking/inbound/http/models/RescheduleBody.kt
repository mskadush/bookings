package booking.modules.booking.inbound.http.models

import kotlinx.serialization.Serializable

/** A new start time for a booking. */
@Serializable
class RescheduleBody(val version: Int, val start: String)
