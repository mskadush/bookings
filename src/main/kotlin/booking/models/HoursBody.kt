package booking.models

import kotlinx.serialization.Serializable

/** Opening hours of one weekday, as local `HH:mm`. */
@Serializable
class HoursBody(val open: String, val close: String)
