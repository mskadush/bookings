package booking.modules.booking.inbound.http

import booking.modules.booking.domain.StaffAccessService
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

/** `GET /staff/me`: the caller's assignments valid today, so the staff app never reads them from the token. */
fun Route.staffMeRoute(access: StaffAccessService) {
    get("/staff/me") {
        call.respond(access.assignments(call.staffSubject()))
    }
}
