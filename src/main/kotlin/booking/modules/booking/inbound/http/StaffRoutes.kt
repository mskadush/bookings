package booking.modules.booking.inbound.http

import booking.modules.booking.domain.StaffAccessService
import booking.modules.booking.inbound.http.models.AssignmentResponse
import booking.modules.booking.inbound.http.models.toResponse
import booking.modules.booking.inbound.http.resources.StaffMeResource
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import za.skadush.framework.http.get
import za.skadush.framework.http.requestContext
import za.skadush.framework.models.PageResponse
import kotlin.reflect.typeOf

/** `GET /staff/me`: the caller's assignments valid today, so the staff app never reads them from the token. */
fun Route.staffMeRoute(access: StaffAccessService) {
    get<StaffMeResource>(staffOnly, "staff:me") { r ->
        call.respond(access.assignments(requestContext().userId).paged(r.page, r.size) { it.toResponse() })
    }.documented<StaffMeResource>("getStaffMe", typeOf<PageResponse<AssignmentResponse>>())
}
