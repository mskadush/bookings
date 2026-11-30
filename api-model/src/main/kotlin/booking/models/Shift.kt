package booking.models

import kotlinx.serialization.Serializable

/** A shift or leave of one advisor. [kind] is SHIFT or LEAVE. */
@Serializable
class Shift(val id: ShiftId, val kind: String, val from: String, val to: String)
