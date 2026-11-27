package booking.platform.infrastructure.ktor

import booking.CompositionRoot
import booking.modules.booking.inbound.http.confirmRoute
import booking.modules.booking.inbound.http.customerChangeRoutes
import booking.modules.booking.inbound.http.pickerRoutes
import booking.modules.booking.inbound.http.scheduleRoutes
import booking.modules.booking.inbound.http.staffBookingRoutes
import booking.modules.booking.inbound.http.staffMeRoute
import booking.platform.infrastructure.auth.installAuth
import booking.platform.infrastructure.auth.signedIn
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.routing.routing
import za.skadush.framework.http.installEdgeKit

/** The whole API, wired from [root]. */
fun Application.module(root: CompositionRoot) {
    val booking = root.booking
    installEdgeKit(root.platform.edgeKit)
    install(StatusPages) { exception<Throwable> { call, cause -> call.respondFailure(cause) } }
    installAuth(root.platform.customerAuth, root.platform.staffAuth)
    booking.authorizerBoot.boot()
    monitor.subscribe(ApplicationStopped) { booking.branchNotifications.close() }
    routing {
        opsRoutes()
        signedIn {
            pickerRoutes(booking.availability)
            confirmRoute(booking.confirm)
            customerChangeRoutes(booking.changes)
            staffMeRoute(booking.access)
            scheduleRoutes(booking.policies, booking.schedule, booking.advisors)
            staffBookingRoutes(
                booking.access, booking.policies, booking.calendar, booking.branchEvents, booking.changes,
            )
        }
    }
}
