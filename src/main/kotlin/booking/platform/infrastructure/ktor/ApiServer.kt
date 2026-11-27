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
import booking.modules.booking.inbound.http.BranchPolicies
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
import booking.platform.infrastructure.auth.signedIn
import booking.platform.infrastructure.persistence.Db
import io.github.bucket4j.Bandwidth
import io.github.bucket4j.Bucket
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.routing.routing
import java.time.Clock
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import za.skadush.framework.authz.AuthzEngine
import za.skadush.framework.context.ContextGate
import za.skadush.framework.context.RoleVocabulary
import za.skadush.framework.http.EdgeKit
import za.skadush.framework.http.installEdgeKit

/** The whole API. Auth providers and the clock come from the caller so tests can fix them. */
fun Application.module(db: Db, clock: Clock, customerAuth: AuthSetup, staffAuth: AuthSetup) {
    val engine = AuthzEngine()
    installEdgeKit(buildEdgeKit(engine))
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
    val policies = BranchPolicies(access, engine)
    routing {
        opsRoutes()
        signedIn {
            pickerRoutes(availability)
            confirmRoute(confirm)
            customerChangeRoutes(changes)
            staffMeRoute(access)
            scheduleRoutes(policies, schedule, advisors)
            staffBookingRoutes(access, policies, calendar, branchEvents, changes)
        }
    }
}

private const val REQUESTS_PER_MINUTE = 1000L
private const val MAX_BODY_BYTES = 1_048_576L

// One bucket per rate-limit key; the edge asks for it by key on every call.
private fun buildEdgeKit(engine: AuthzEngine): EdgeKit {
    val buckets = ConcurrentHashMap<String, Bucket>()
    val limit = Bandwidth.builder()
        .capacity(REQUESTS_PER_MINUTE)
        .refillGreedy(REQUESTS_PER_MINUTE, Duration.ofMinutes(1))
        .build()
    return EdgeKit(
        gate = ContextGate(engine),
        vocabulary = RoleVocabulary(),
        rateLimitBucket = { key -> buckets.computeIfAbsent(key) { Bucket.builder().addLimit(limit).build() } },
        maxBodyBytes = MAX_BODY_BYTES,
        activeProfiles = emptySet(),
        testRouteProfiles = emptySet(),
    )
}
