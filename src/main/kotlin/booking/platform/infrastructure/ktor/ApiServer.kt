package booking.platform.infrastructure.ktor

import booking.modules.booking.inbound.http.confirmRoute
import booking.modules.booking.inbound.http.customerChangeRoutes
import booking.modules.booking.inbound.http.pickerRoutes
import booking.modules.booking.inbound.http.scheduleRoutes
import booking.modules.booking.inbound.http.staffBookingRoutes
import booking.modules.booking.inbound.http.staffMeRoute
import booking.modules.booking.outbound.events.BranchNotificationSource
import booking.platform.infrastructure.auth.AuthSetup
import booking.platform.infrastructure.auth.installAuth
import booking.platform.infrastructure.persistence.Db
import booking.platform.infrastructure.persistence.Violation
import booking.platform.infrastructure.persistence.violation
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import java.time.Clock
import java.time.DateTimeException
import java.time.LocalDate
import java.util.UUID

/** A UUID path or query parameter. */
fun ApplicationCall.uuid(name: String): UUID =
    runCatching { UUID.fromString(parameters[name]) }.getOrNull()
        ?: throw ApiError(HttpStatusCode.BadRequest, "bad_$name")

/** A numeric path or query parameter. */
fun ApplicationCall.int(name: String): Int =
    parameters[name]?.toIntOrNull() ?: throw ApiError(HttpStatusCode.BadRequest, "bad_$name")

/** The `day` query parameter as a local date. */
fun ApplicationCall.day(): LocalDate = LocalDate.parse(parameters["day"].orEmpty())

/** The whole API. Auth providers and the clock come from the caller so tests can fix them. */
fun Application.module(db: Db, clock: Clock, customerAuth: AuthSetup, staffAuth: AuthSetup) {
    install(ContentNegotiation) { json() }
    install(StatusPages) {
        exception<ApiError> { call, e -> call.respondError(e) }
        exception<IllegalArgumentException> { call, _ -> call.respondBad() }
        exception<DateTimeException> { call, _ -> call.respondBad() }
        exception<BadRequestException> { call, _ -> call.respondBad() }
        exception<ContentTransformationException> { call, _ -> call.respondBad() }
        exception<ExposedSQLException> { call, e -> call.respondSql(e) }
    }
    installAuth(customerAuth, staffAuth)
    val events = BranchNotificationSource(db.cfg)
    monitor.subscribe(ApplicationStopped) { events.close() }
    routing {
        get("/healthz") { call.respondText("ok") }
        authenticate("customer") {
            pickerRoutes(db, clock)
            confirmRoute(db, clock)
            customerChangeRoutes(db, clock)
        }
        authenticate("staff") {
            staffMeRoute(db, clock)
            scheduleRoutes(db, clock)
            staffBookingRoutes(db, clock, events)
        }
    }
}

private suspend fun ApplicationCall.respondError(e: ApiError) =
    respondText(e.body(), ContentType.Application.Json, e.status)

private suspend fun ApplicationCall.respondBad() = respondError(ApiError(HttpStatusCode.BadRequest, "bad_request"))

// An id that points at nothing (unknown skill, say) is the caller's mistake, not a server fault.
private suspend fun ApplicationCall.respondSql(e: ExposedSQLException) {
    if (e.violation != Violation.MISSING_REFERENCE) throw e
    respondError(ApiError(HttpStatusCode.BadRequest, "unknown_reference"))
}
