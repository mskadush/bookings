package booking.modules.booking.inbound.http

import booking.models.AdvisorId
import booking.models.BranchId
import booking.models.ClosureId
import booking.modules.booking.domain.AdvisorService
import booking.modules.booking.domain.ScheduleService
import booking.modules.booking.domain.models.BookingOperation
import booking.modules.booking.domain.models.Hours
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.domain.models.Span
import booking.modules.booking.inbound.http.models.AdvisorResponse
import booking.modules.booking.inbound.http.models.ClosureBody
import booking.modules.booking.inbound.http.models.ClosureResponse
import booking.modules.booking.inbound.http.models.HoursBody
import booking.modules.booking.inbound.http.models.IdBody
import booking.modules.booking.inbound.http.models.ShiftResponse
import booking.modules.booking.inbound.http.models.toResponse
import booking.modules.booking.inbound.http.resources.AdvisorsResource
import booking.modules.booking.inbound.http.resources.ClosureCreateResource
import booking.modules.booking.inbound.http.resources.ClosureResource
import booking.modules.booking.inbound.http.resources.ClosuresResource
import booking.modules.booking.inbound.http.resources.HoursResource
import booking.modules.booking.inbound.http.resources.ShiftsResource
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import za.skadush.framework.context.RequestContext
import za.skadush.framework.http.Access
import za.skadush.framework.http.delete
import za.skadush.framework.http.get
import za.skadush.framework.http.post
import za.skadush.framework.http.put
import za.skadush.framework.http.receiveBody
import za.skadush.framework.http.requestContext
import za.skadush.framework.models.PageResponse
import java.util.UUID
import kotlin.reflect.typeOf

// The route's branch, once the caller is known to hold the operation's permission there.
internal class Managed(val ctx: RequestContext, val branchId: BranchId)

internal suspend fun RoutingContext.managed(policies: BranchPolicies, branch: UUID, op: BookingOperation): Managed {
    val ctx = requestContext()
    val branchId = BranchId(branch)
    policies.manage.check(ctx, branchId, op)
    return Managed(ctx, branchId)
}

/** Manager routes that change a schedule. Each runs under the exclusive branch lock, then reconciles bookings. */
fun Route.scheduleRoutes(policies: BranchPolicies, schedule: ScheduleService, advisors: AdvisorService) {
    val manage = Access.Policy(policies.manage)
    put<HoursResource>(manage, "schedule-hours:put", HttpStatusCode.NoContent) { r ->
        val m = managed(policies, r.branch, Operations.HoursPut)
        val body = receiveBody<HoursBody>()
        schedule.setOpeningHours(m.ctx, m.branchId, r.weekday, Hours(body.open, body.close))
        call.respond(HttpStatusCode.NoContent)
    }.documented<HoursResource>("putOpeningHours", request = typeOf<HoursBody>(), status = HttpStatusCode.NoContent)
    post<ClosureCreateResource>(manage, "schedule-closure:create", HttpStatusCode.Created) { r ->
        val m = managed(policies, r.branch, Operations.ClosureCreate)
        val body = receiveBody<ClosureBody>()
        val id = schedule.addClosure(m.ctx, m.branchId, Span(body.from, body.to), body.reason)
        call.respond(HttpStatusCode.Created, IdBody(id.value))
    }.documented<ClosureCreateResource>(
        "createClosure", typeOf<IdBody>(), typeOf<ClosureBody>(), HttpStatusCode.Created,
    )
    delete<ClosureResource>(manage, "schedule-closure:delete", HttpStatusCode.NoContent) { r ->
        val m = managed(policies, r.branch, Operations.ClosureDelete)
        schedule.removeClosure(m.ctx, m.branchId, ClosureId(r.closure))
        call.respond(HttpStatusCode.NoContent)
    }.documented<ClosureResource>("deleteClosure", status = HttpStatusCode.NoContent)
    scheduleReads(policies, schedule, advisors)
    advisorRoutes(policies, schedule, advisors)
}

/** Manager reads for the schedule screen: closures, advisors and one advisor's shifts in a window. */
private fun Route.scheduleReads(policies: BranchPolicies, schedule: ScheduleService, advisors: AdvisorService) {
    val manage = Access.Policy(policies.manage)
    get<ClosuresResource>(manage, "schedule-closure:list") { r ->
        val m = managed(policies, r.branch, Operations.ClosureList)
        val closures = schedule.closures(m.ctx, m.branchId, Span(r.from, r.to))
        call.respond(closures.paged(r.page, r.size) { it.toResponse() })
    }.documented<ClosuresResource>("listClosures", typeOf<PageResponse<ClosureResponse>>())
    get<AdvisorsResource>(manage, "schedule-advisor:list") { r ->
        val m = managed(policies, r.branch, Operations.AdvisorList)
        call.respond(advisors.advisors(m.ctx, m.branchId).paged(r.page, r.size) { it.toResponse() })
    }.documented<AdvisorsResource>("listAdvisors", typeOf<PageResponse<AdvisorResponse>>())
    get<ShiftsResource>(manage, "schedule-shift:list") { r ->
        val m = managed(policies, r.branch, Operations.ShiftList)
        val shifts = schedule.shifts(m.ctx, m.branchId, AdvisorId(r.advisor), Span(r.from, r.to))
        call.respond(shifts.paged(r.page, r.size) { it.toResponse() })
    }.documented<ShiftsResource>("listShifts", typeOf<PageResponse<ShiftResponse>>())
}
