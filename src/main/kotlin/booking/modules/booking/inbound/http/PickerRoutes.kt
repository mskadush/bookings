package booking.modules.booking.inbound.http

import booking.models.AppointmentTypeId
import booking.models.BranchId
import booking.models.SkillId
import booking.modules.booking.domain.AvailabilityService
import booking.modules.booking.inbound.http.models.AppointmentTypeResponse
import booking.modules.booking.inbound.http.models.BranchSummaryResponse
import booking.modules.booking.inbound.http.models.FreeTimesResponse
import booking.modules.booking.inbound.http.models.toResponse
import booking.modules.booking.inbound.http.resources.BranchesResource
import booking.modules.booking.inbound.http.resources.FreeTimesResource
import booking.modules.booking.inbound.http.resources.TypesResource
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import za.skadush.framework.http.get
import za.skadush.framework.models.PageResponse
import kotlin.reflect.typeOf

/** Picker routes: services, branches by skill, free times of a day. */
fun Route.pickerRoutes(availability: AvailabilityService) {
    get<TypesResource>(customers, "type:list") { r ->
        call.respond(availability.types().paged(r.page, r.size) { it.toResponse() })
    }.documented<TypesResource>("listTypes", typeOf<PageResponse<AppointmentTypeResponse>>())
    get<BranchesResource>(customers, "branch:list") { r ->
        call.respond(availability.branches(SkillId(r.skill)).paged(r.page, r.size) { it.toResponse() })
    }.documented<BranchesResource>("listBranches", typeOf<PageResponse<BranchSummaryResponse>>())
    get<FreeTimesResource>(customers, "branch:free") { r ->
        val free = availability.freeTimes(BranchId(r.branch), AppointmentTypeId(r.type), r.day)
        call.respond(FreeTimesResponse(free.zone.id, free.starts.map { it.toString() }))
    }.documented<FreeTimesResource>("getFreeTimes", typeOf<FreeTimesResponse>())
}
