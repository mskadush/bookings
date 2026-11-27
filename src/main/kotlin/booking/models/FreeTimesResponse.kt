package booking.models

import kotlinx.serialization.Serializable

/** Free start times for one day, as UTC instants. */
@Serializable
data class FreeTimesResponse(val timeZone: String, val starts: List<String>)
