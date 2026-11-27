package booking.platform.infrastructure.ktor

import booking.modules.booking.inbound.http.documented
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.openapi.OpenApiDoc
import io.ktor.openapi.OpenApiInfo
import io.ktor.resources.Resource
import io.ktor.server.application.Application
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.application
import io.ktor.server.routing.openapi.OpenApiDocSource
import kotlinx.serialization.Serializable
import za.skadush.framework.http.Access
import za.skadush.framework.http.WireJson
import za.skadush.framework.http.edgeKit
import za.skadush.framework.http.get

@Serializable
@Resource("/healthz")
class HealthzResource

@Serializable
@Resource("/openapi.json")
class OpenApiResource

/** The liveness probe and the machine-readable contract; both are public and described like every other route. */
fun Route.opsRoutes() {
    get<HealthzResource>(Access.Public("liveness probe carries no data")) { call.respondText("ok") }
        .documented<HealthzResource>("getHealth")
    val document by lazy { openApiText(application) }
    get<OpenApiResource>(Access.Public("the contract is published for client generators")) {
        respondDocument(document)
    }.documented<OpenApiResource>("getOpenApi")
}

private suspend fun RoutingContext.respondDocument(document: String) =
    call.respondText(document, ContentType.Application.Json, HttpStatusCode.OK)

private fun openApiText(app: Application): String = OpenApiDocSource.Routing(
    contentType = ContentType.Application.Json,
    schemaInference = WireJson.schemaInference,
    routes = { a -> a.edgeKit.registry.entries().asSequence().map { it.node } },
).read(app, OpenApiDoc(openapi = "3.1.0", info = OpenApiInfo(title = "Booking API", version = "1.0.0"))).content
