package booking

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.sql.Connection
import java.time.Clock
import java.time.DateTimeException
import java.time.LocalDate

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

/** Runs blocking JDBC off the Netty event loop. */
suspend fun <T> blocking(block: () -> T): T = withContext(Dispatchers.IO) { block() }

/** Reads off the event loop. */
suspend fun <T> Db.reading(block: (Connection) -> T): T = blocking { read(block) }

/** A numeric path or query parameter. */
fun ApplicationCall.long(name: String): Long =
    parameters[name]?.toLongOrNull() ?: throw ApiError(HttpStatusCode.BadRequest, "bad_$name")

/** The `day` query parameter as a local date. */
fun ApplicationCall.day(): LocalDate = LocalDate.parse(parameters["day"].orEmpty())

/** The whole API. Auth providers and the clock come from the caller so tests can fix them. */
fun Application.module(db: Db, clock: Clock, customerAuth: AuthSetup, staffAuth: AuthSetup) {
    install(ContentNegotiation) { json() }
    install(StatusPages) {
        exception<ApiError> { call, e -> call.respondError(e) }
        exception<IllegalArgumentException> { call, _ -> call.respondBad() }
        exception<DateTimeException> { call, _ -> call.respondBad() }
    }
    installAuth(customerAuth, staffAuth)
    routing {
        get("/healthz") { call.respondText("ok") }
        authenticate("customer") {
            pickerRoutes(db, clock)
            confirmRoute(db, clock)
        }
        authenticate("staff") { scheduleRoutes(db) }
    }
}

private suspend fun ApplicationCall.respondError(e: ApiError) =
    respondText(e.body(), ContentType.Application.Json, e.status)

private suspend fun ApplicationCall.respondBad() = respondError(ApiError(HttpStatusCode.BadRequest, "bad_request"))
