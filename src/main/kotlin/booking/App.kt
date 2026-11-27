package booking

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
import io.opentelemetry.api.GlobalOpenTelemetry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import java.time.Clock
import java.time.DateTimeException
import java.time.LocalDate

/** Runs blocking JDBC off the Netty event loop. */
suspend fun <T> blocking(block: () -> T): T = withContext(Dispatchers.IO) { block() }

/** Reads off the event loop. */
suspend fun <T> Db.reading(block: JdbcTransaction.() -> T): T = blocking { tx(block) }

/** A numeric path or query parameter. */
fun ApplicationCall.long(name: String): Long =
    parameters[name]?.toLongOrNull() ?: throw ApiError(HttpStatusCode.BadRequest, "bad_$name")

/** The `day` query parameter as a local date. */
fun ApplicationCall.day(): LocalDate = LocalDate.parse(parameters["day"].orEmpty())

/** The whole API. Auth providers and the clock come from the caller so tests can fix them. */
fun Application.module(
    db: Db,
    clock: Clock,
    customerAuth: AuthSetup,
    staffAuth: AuthSetup,
    tier3: Tier3,
) {
    install(ContentNegotiation) { json() }
    install(StatusPages) {
        exception<ApiError> { call, e -> call.respondError(e) }
        exception<IllegalArgumentException> { call, _ -> call.respondBad() }
        exception<DateTimeException> { call, _ -> call.respondBad() }
        exception<BadRequestException> { call, _ -> call.respondBad() }
        exception<ContentTransformationException> { call, _ -> call.respondBad() }
        exception<ExposedSQLException> { call, e -> call.respondSql(e) }
    }
    installAuth(customerAuth, staffAuth, tier3.tenants)
    val cache = tier3.cache.also { it.observe(GlobalOpenTelemetry.getMeter("booking")) }
    db.onBranchCommit.add(cache::evict)
    val events = tier3.events
    monitor.subscribe(ApplicationStopped) { events.close() }
    routing {
        get("/healthz") { call.respondText("ok") }
        authenticate("customer") {
            pickerRoutes(db, clock, cache, tier3.room::viewed)
            confirmRoute(db, clock, tier3.room)
            customerChangeRoutes(db, clock)
            waitingRoomRoutes(db, clock, tier3.room)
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
