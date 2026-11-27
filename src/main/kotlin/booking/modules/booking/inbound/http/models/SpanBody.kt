package booking.modules.booking.inbound.http.models

import kotlinx.serialization.Serializable

/** A closure, shift or leave. [kind] is read only for shifts. */
@Serializable
class SpanBody(val from: String, val to: String, val reason: String = "", val kind: String = "SHIFT")
