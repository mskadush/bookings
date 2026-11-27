package booking.platform.infrastructure.ktor

import booking.modules.booking.domain.AdvisorService
import booking.modules.booking.domain.AuthorizerBoot
import booking.modules.booking.domain.AvailabilityService
import booking.modules.booking.domain.BookingChangeService
import booking.modules.booking.domain.BookingConfirmService
import booking.modules.booking.domain.BranchEventsService
import booking.modules.booking.domain.CalendarService
import booking.modules.booking.domain.ReassignService
import booking.modules.booking.domain.ScheduleService
import booking.modules.booking.domain.StaffAccessService
import booking.modules.booking.inbound.http.confirmRoute
import booking.modules.booking.inbound.http.customerChangeRoutes
import booking.modules.booking.inbound.http.pickerRoutes
import booking.modules.booking.inbound.http.scheduleRoutes
import booking.modules.booking.inbound.http.staffBookingRoutes
import booking.modules.booking.inbound.http.staffMeRoute
import booking.modules.booking.outbound.events.BookingEventPublisher
import booking.modules.booking.outbound.events.BranchNotificationSource
import booking.modules.booking.outbound.persistence.BranchLock
import booking.platform.infrastructure.auth.AuthSetup
import booking.platform.infrastructure.auth.installAuth
import booking.platform.infrastructure.persistence.Db
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** A UUID path or query parameter. */
fun ApplicationCall.uuid(name: String): UUID =
    runCatching { UUID.fromString(parameters[name]) }.getOrNull()
        ?: throw refusal(HttpStatusCode.BadRequest, "bad_$name")

/** A numeric path or query parameter. */
fun ApplicationCall.int(name: String): Int =
    parameters[name]?.toIntOrNull() ?: throw refusal(HttpStatusCode.BadRequest, "bad_$name")

/** The `day` query parameter as a local date. */
fun ApplicationCall.day(): LocalDate = LocalDate.parse(parameters["day"].orEmpty())

/** The whole API. Auth providers and the clock come from the caller so tests can fix them. */
fun Application.module(db: Db, clock: Clock, customerAuth: AuthSetup, staffAuth: AuthSetup) {
    install(ContentNegotiation) { json() }
    install(StatusPages) { exception<Throwable> { call, cause -> call.respondFailure(cause) } }
    installAuth(customerAuth, staffAuth)
    AuthorizerBoot(db).boot()
    val events = BranchNotificationSource(db.cfg)
    monitor.subscribe(ApplicationStopped) { events.close() }
    val lock = BranchLock(db)
    val publisher = BookingEventPublisher()
    val reassign = ReassignService(clock, publisher)
    val confirm = BookingConfirmService(lock, clock, publisher)
    val changes = BookingChangeService(db, lock, clock, publisher)
    val schedule = ScheduleService(db, lock, reassign)
    val advisors = AdvisorService(db, lock, reassign)
    val availability = AvailabilityService(db, clock)
    val access = StaffAccessService(db, clock)
    val calendar = CalendarService(db, clock)
    val branchEvents = BranchEventsService(events)
    routing {
        get("/healthz") { call.respondText("ok") }
        authenticate("customer") {
            pickerRoutes(availability)
            confirmRoute(confirm)
            customerChangeRoutes(changes)
        }
        authenticate("staff") {
            staffMeRoute(access)
            scheduleRoutes(access, schedule, advisors)
            staffBookingRoutes(access, calendar, branchEvents, changes)
        }
    }
}
