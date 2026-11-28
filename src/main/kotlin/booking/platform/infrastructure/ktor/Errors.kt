package booking.platform.infrastructure.ktor

import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import za.skadush.framework.models.ModulithException

/** Metadata keys with this prefix are public: the error glue merges their JSON value into the response top level. */
const val BODY_PREFIX = "body."

// TODO: MS - these types of wrapper function breaks the rule of grep unique messages. Always write the message at the call site.
/** A 409: the request cannot be applied to the current state. [code] is the stable key the client reads. */
fun conflict(code: String, body: Map<String, String> = emptyMap(), cause: Throwable? = null) =
    ModulithException(
        displayMessage = "The request conflicts with the current state.",
        message = code,
        statusCode = HttpStatusCode.Conflict,
        errorCode = code,
        metadata = body.mapKeys { BODY_PREFIX + it.key },
        fault = null,
    ).also { if (cause != null) it.initCause(cause) }

/** A missing row is a 409 `<what>_not_found`, never a 404. */
fun notFound(what: String) = conflict("${what}_not_found")

/** A 4xx the edge raises itself: bad token, missing role, unparseable parameter. */
fun refusal(status: HttpStatusCode, code: String) = ModulithException(
    displayMessage = "The request was refused.",
    message = code,
    statusCode = status,
    errorCode = code,
)

/** A JSON array of strings as a public metadata value. */
fun jsonStrings(values: List<String>): String = JsonArray(values.map { JsonPrimitive(it) }).toString()
