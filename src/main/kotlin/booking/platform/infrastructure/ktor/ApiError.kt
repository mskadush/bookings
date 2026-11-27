package booking.platform.infrastructure.ktor

import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A failure with an HTTP status and a machine-readable code. Rolls back any open transaction. */
class ApiError(
    val status: HttpStatusCode,
    val code: String,
    val extra: JsonObject = JsonObject(emptyMap()),
    cause: Throwable? = null,
) : RuntimeException(code, cause) {
    /** The response body: the code plus any extra fields. */
    fun body(): String = buildJsonObject {
        put("error", code)
        extra.forEach { (k, v) -> put(k, v) }
    }.toString()

    companion object {
        fun notFound(what: String) = ApiError(HttpStatusCode.NotFound, "${what}_not_found")
    }
}
