package booking.modules.booking.inbound.http

import booking.models.AppointmentTypeId
import booking.models.BranchId
import booking.models.SkillId
import booking.modules.booking.domain.AvailabilityService
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.domain.models.Span
import booking.modules.booking.inbound.http.models.AppointmentTypeResponse
import booking.modules.booking.inbound.http.models.BranchSummaryResponse
import booking.modules.booking.inbound.http.models.FreeTimesResponse
import booking.modules.booking.inbound.http.models.toResponse
import booking.modules.booking.inbound.http.resources.BranchesResource
import booking.modules.booking.inbound.http.resources.FreeTimesResource
import booking.modules.booking.inbound.http.resources.TypesResource
import booking.platform.infrastructure.ktor.rest
import io.ktor.http.HttpMethod
import io.ktor.server.routing.Route
import za.skadush.framework.http.EndpointDefiner
import za.skadush.framework.models.PageResponse

/**
 * Picker routes, all reads: services, branches by skill, free times of a window. A free-times read lists the booked
 * slots of the window and takes no lock, so a slot shown free can still be taken before the confirm.
 */
fun Route.pickerRoutes(availability: AvailabilityService, define: EndpointDefiner) {
    val types = define.customer<TypesResource, PageResponse<AppointmentTypeResponse>>(Operations.TypesList) { ctx, r ->
        availability.types(ctx, r.page, r.size).map { it.toResponse() }
    }
    val branches = define.customer<BranchesResource, PageResponse<BranchSummaryResponse>>(
        Operations.BranchesList,
    ) { ctx, r ->
        availability.branches(ctx, SkillId(r.skill), r.page, r.size).map { it.toResponse() }
    }
    val freeTimes = define.customer<FreeTimesResource, FreeTimesResponse>(Operations.BranchFree) { ctx, r ->
        val free = availability.freeTimes(ctx, BranchId(r.branch), AppointmentTypeId(r.type), Span(r.from, r.to))

        FreeTimesResponse(free.starts.map { it.toString() })
    }

    rest(HttpMethod.Get, customers, types)
    rest(HttpMethod.Get, customers, branches)
    rest(HttpMethod.Get, customers, freeTimes)
}
