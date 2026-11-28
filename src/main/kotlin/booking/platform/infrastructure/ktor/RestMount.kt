package booking.platform.infrastructure.ktor

import booking.platform.infrastructure.auth.customerEmail
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.openapi.describe
import kotlinx.coroutines.flow.Flow
import za.skadush.framework.http.Access
import za.skadush.framework.http.Endpoint
import za.skadush.framework.http.SseEvent
import za.skadush.framework.http.delete
import za.skadush.framework.http.get
import za.skadush.framework.http.openapi.requestOf
import za.skadush.framework.http.openapi.resourceParameters
import za.skadush.framework.http.openapi.responds
import za.skadush.framework.http.post
import za.skadush.framework.http.put
import za.skadush.framework.http.receiveBody
import za.skadush.framework.http.requestContext
import za.skadush.framework.http.sse
import za.skadush.framework.models.ModulithException
import kotlin.reflect.KType
import kotlin.reflect.typeOf

const val JSON = "application/json"
const val EVENT_STREAM = "text/event-stream"

/**
 * The input of an endpoint that reads a JSON body: the matched [resource] (path and query), the decoded [body], and
 * [email], the signed-in customer's email claim, read only by the endpoints that create the customer row.
 */
class Request<R : Any, B : Any>(val resource: R, val body: B, val email: () -> String)

/** The operation id of an [action]: `schedule.shifts.create` becomes `scheduleShiftsCreate`. */
fun operationId(action: String): String =
    action.split('.', ':', '-', '_')
        .mapIndexed { i, word -> if (i == 0) word else word.replaceFirstChar(Char::uppercase) }
        .joinToString("")

/**
 * Documents this route for the OpenAPI document: its operation id, the path and query parameters of [R], the JSON
 * [request] body if it has one, and the [response] body with its success [status]. An [eventStream] route answers
 * `text/event-stream` instead of JSON.
 */
inline fun <reified R : Any> Route.documented(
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

/**
 * Mounts [endpoint] as a REST route for [method] with no body. The action, the response type and the operation id all
 * come from the endpoint, so a route names them nowhere else. A `Unit` output answers [status] with no body.
 */
inline fun <reified R : Any, reified O : Any> Route.rest(
    method: HttpMethod,
    access: Access,
    endpoint: Endpoint<R, O>,
    status: HttpStatusCode = HttpStatusCode.OK,
): Route = verb<R>(method, access, endpoint.action, status) { r ->
    respondWith(status, endpoint(requestContext(), r))
}.documented<R>(operationId(endpoint.action), responseOf<O>(), null, status)

/** Mounts [endpoint] like [rest], for a route whose request carries the JSON body [B]. */
inline fun <reified R : Any, reified B : Any, reified O : Any> Route.restBody(
    method: HttpMethod,
    access: Access,
    endpoint: Endpoint<Request<R, B>, O>,
    status: HttpStatusCode = HttpStatusCode.OK,
): Route = verb<R>(method, access, endpoint.action, status) { r ->
    val ctx = requestContext()
    respondWith(status, endpoint(ctx, Request(r, receiveBody<B>(), call::customerEmail)))
}.documented<R>(operationId(endpoint.action), responseOf<O>(), typeOf<B>(), status)

/** Mounts [endpoint] as a `text/event-stream` route: the flow it returns is the stream. */
inline fun <reified R : Any> Route.stream(access: Access, endpoint: Endpoint<R, Flow<SseEvent>>): Route =
    sse<R>(access, endpoint.action) { r -> endpoint(requestContext(), r) }
        .documented<R>(operationId(endpoint.action), eventStream = true)

@PublishedApi
internal inline fun <reified R : Any> Route.verb(
    method: HttpMethod,
    access: Access,
    action: String,
    status: HttpStatusCode,
    noinline handle: suspend RoutingContext.(R) -> Unit,
): Route = when (method) {
    HttpMethod.Get -> get<R>(access, action, status) { r -> handle(r) }
    HttpMethod.Post -> post<R>(access, action, status) { r -> handle(r) }
    HttpMethod.Put -> put<R>(access, action, status) { r -> handle(r) }
    HttpMethod.Delete -> delete<R>(access, action, status) { r -> handle(r) }
    else -> throw ModulithException(
        statusCode = HttpStatusCode.InternalServerError,
        errorCode = "unsupported_verb",
        displayMessage = "Something went wrong.",
        message = "No REST verb mounts the method",
        metadata = mapOf("method" to method.value),
    )
}

@PublishedApi
internal inline fun <reified O : Any> responseOf(): KType? = if (O::class == Unit::class) null else typeOf<O>()

@PublishedApi
internal suspend inline fun <reified O : Any> RoutingContext.respondWith(status: HttpStatusCode, out: O) {
    if (out is Unit) call.respond(status) else call.respond(status, out)
}
