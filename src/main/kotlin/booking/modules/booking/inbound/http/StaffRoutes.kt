package booking.modules.booking.inbound.http

import booking.modules.booking.domain.StaffAccessService
import booking.modules.booking.inbound.http.models.AssignmentResponse
import booking.modules.booking.inbound.http.models.toResponse
import booking.modules.booking.inbound.http.resources.StaffMeResource
import booking.platform.infrastructure.ktor.rest
import io.ktor.http.HttpMethod
import io.ktor.server.routing.Route
import za.skadush.framework.http.EndpointDefiner
import za.skadush.framework.models.PageResponse

/**
 * `GET /staff/me`: the caller's assignments valid today, so the staff app never reads them from the token. The page
 * is read for the caller's own subject, so the service asks no permission.
 */
fun Route.staffMeRoute(access: StaffAccessService, define: EndpointDefiner) {
    val me = define.staff<StaffMeResource, PageResponse<AssignmentResponse>>("staff:me") { ctx, r ->
        access.assignments(ctx.userId, r.page, r.size).map { it.toResponse() }
    }

    rest(HttpMethod.Get, staffOnly, me)
}
