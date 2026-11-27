package booking.modules.booking.inbound.http

import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import io.ktor.server.routing.openapi.describe
import za.skadush.framework.http.openapi.requestOf
import za.skadush.framework.http.openapi.resourceParameters
import za.skadush.framework.http.openapi.responds
import kotlin.reflect.KType

internal const val JSON = "application/json"
internal const val EVENT_STREAM = "text/event-stream"

/**
 * Documents this route for the OpenAPI document: its operation id, the path and query parameters of [R], the JSON
 * [request] body if it has one, and the [response] body with its success [status]. An [eventStream] route answers
 * `text/event-stream` instead of JSON.
 */
internal inline fun <reified R : Any> Route.documented(
    id: String,
    response: KType? = null,
    request: KType? = null,
    status: HttpStatusCode = HttpStatusCode.OK,
    eventStream: Boolean = false,
): Route = describe {
    operationId = id
    resourceParameters<R>()
    if (request != null) requestOf(request, listOf(JSON))
    responds(status, response, listOf(if (eventStream) EVENT_STREAM else JSON), eventStream = eventStream)
}
