package booking.modules.booking.inbound.http.models

import kotlinx.serialization.Serializable

/** Free start times of a window, as UTC instants. */
@Serializable
class FreeTimesResponse(val starts: List<String>)
