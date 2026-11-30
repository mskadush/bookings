package booking.platform.infrastructure.ktor

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** Metadata keys with this prefix are public: the error glue merges their JSON value into the response top level. */
const val BODY_PREFIX = "body."

/** A JSON array of strings as a public metadata value. */
fun jsonStrings(values: List<String>): String = JsonArray(values.map { JsonPrimitive(it) }).toString()
