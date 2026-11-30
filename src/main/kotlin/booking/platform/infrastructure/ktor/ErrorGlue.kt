package booking.platform.infrastructure.ktor

import booking.platform.infrastructure.persistence.Violation
import booking.platform.infrastructure.persistence.violation
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.slf4j.LoggerFactory
import za.skadush.framework.http.ErrorMapping
import za.skadush.framework.models.ModulithException
import java.time.DateTimeException

private val log = LoggerFactory.getLogger("booking.errors")
private val mapping = ErrorMapping("booking")

/**
 * Answers a thrown failure as `{code, message, ...}`.
 *
 * The library's ErrorMapping logs every ModulithException at ERROR and has no slot for public extras (`nearby`),
 * so those are handled here: 409 at WARN, 5xx at ERROR, other statuses unlogged. Anything else goes to the library.
 */
suspend fun ApplicationCall.respondFailure(cause: Throwable) {
    if (cause is CancellationException || cause !is Exception) throw cause
    when (val known = known(cause)) {
        null -> {
            val (status, body) = mapping.map(cause)
            respondText(Json.encodeToString(body), ContentType.Application.Json, status)
        }
        else -> {
            when {
                known.statusCode == HttpStatusCode.Conflict -> log.warn("409 {} {}", known.errorCode, known.metadata)
                known.statusCode.value >= SERVER_ERROR ->
                    log.error("{} {}", known.statusCode.value, known.message, known)
            }
            respondText(body(known), ContentType.Application.Json, known.statusCode)
        }
    }
}

private const val SERVER_ERROR = 500

// Parse failures keep their 400; an id that points at nothing is a conflict, not a server fault.
private fun known(cause: Exception): ModulithException? = when {
    cause is ModulithException -> cause
    cause is IllegalArgumentException || cause is DateTimeException -> ModulithException(
        statusCode = HttpStatusCode.BadRequest,
        errorCode = "invalid_request",
        displayMessage = "The request could not be read.",
        message = "A request parameter or body field could not be parsed",
    )
    cause is ExposedSQLException && cause.violation == Violation.MISSING_REFERENCE -> ModulithException(
        statusCode = HttpStatusCode.Conflict,
        errorCode = "unknown_reference",
        displayMessage = "The request points at something that does not exist.",
        message = "A write referenced a row that does not exist",
    )
    else -> null
}

private fun body(e: ModulithException): String = buildJsonObject {
    put("code", e.errorCode)
    put("message", e.displayMessage)
    e.metadata.forEach { (k, v) ->
        if (k.startsWith(BODY_PREFIX)) put(k.removePrefix(BODY_PREFIX), Json.parseToJsonElement(v))
    }
}.toString()
