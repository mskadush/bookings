package booking.modules.booking.domain

import booking.platform.infrastructure.ktor.ApiError
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

internal fun conflict(code: String, times: List<Instant> = emptyList(), cause: Throwable? = null): ApiError {
    val nearby = if (times.isEmpty()) emptyMap() else mapOf("nearby" to JsonArray(times.map { JsonPrimitive("$it") }))
    return ApiError(HttpStatusCode.Conflict, code, JsonObject(nearby), cause)
}
