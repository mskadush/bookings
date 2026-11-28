package booking.models

import kotlinx.serialization.Serializable

/** One dated span a branch is open, as the schedule screen lists it. Times are UTC instants. */
@Serializable
class OpeningSpan(val from: String, val to: String)
