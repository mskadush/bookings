package booking.modules.booking.inbound.http.models

import kotlinx.serialization.Serializable

/** Free start times for one day, as UTC instants. */
@Serializable
class FreeTimesResponse(val timeZone: String, val starts: List<String>)
