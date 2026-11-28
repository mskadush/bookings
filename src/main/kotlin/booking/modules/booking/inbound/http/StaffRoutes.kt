package booking.modules.booking.inbound.http

import booking.modules.booking.domain.StaffAccessService
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.inbound.http.models.AssignmentResponse
import booking.modules.booking.inbound.http.models.toResponse
import booking.modules.booking.inbound.http.resources.StaffMeResource
import booking.platform.infrastructure.ktor.rest
import io.ktor.http.HttpMethod
import io.ktor.server.routing.Route
import za.skadush.framework.http.EndpointDefiner
import za.skadush.framework.models.PageResponse

private const val ME_REASON = "the page is the caller's own, so no permission applies; the gate needs a staff sign-in"

/**
 * `GET /staff/me`: the caller's assignments valid today, so the staff app never reads them from the token. The
 * page is read for the caller's own subject, so the service asks no permission and the gate keeps the staff sign-in.
 */
fun Route.staffMeRoute(access: StaffAccessService, define: EndpointDefiner) {
    val me = define<StaffMeResource, PageResponse<AssignmentResponse>>(
        Operations.StaffMe.id, StaffSignedIn, ME_REASON,
    ) { ctx, r ->
        access.assignments(ctx, r.page, r.size).map { it.toResponse() }
    }

    rest(HttpMethod.Get, staffOnly, me)
}
