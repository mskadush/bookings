package booking.models

import kotlinx.serialization.Serializable

/** A closure as the schedule screen lists it. Times are UTC instants. */
@Serializable
class Closure(val id: ClosureId, val from: String, val to: String, val reason: String)
