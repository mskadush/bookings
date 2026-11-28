package booking.modules.booking.inbound.http

import booking.models.AdvisorId
import booking.models.BranchId
import booking.models.ClosureId
import booking.modules.booking.domain.AdvisorService
import booking.modules.booking.domain.ScheduleService
import booking.modules.booking.domain.models.Hours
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
import za.skadush.framework.http.delete
import za.skadush.framework.http.get
import za.skadush.framework.http.post
import za.skadush.framework.http.put
import za.skadush.framework.http.receiveBody
import za.skadush.framework.http.requestContext
import za.skadush.framework.models.PageResponse
import kotlin.reflect.typeOf

/** Manager routes that change a schedule. Each runs under the exclusive branch lock, then reconciles bookings. */
fun Route.scheduleRoutes(schedule: ScheduleService, advisors: AdvisorService) {
    put<HoursResource>(staffOnly, "schedule-hours:put", HttpStatusCode.NoContent) { r ->
        val ctx = requestContext()
        val body = receiveBody<HoursBody>()
        schedule.setOpeningHours(ctx, BranchId(r.branch), r.weekday, Hours(body.open, body.close))
        call.respond(HttpStatusCode.NoContent)
    }.documented<HoursResource>("putOpeningHours", request = typeOf<HoursBody>(), status = HttpStatusCode.NoContent)
    post<ClosureCreateResource>(staffOnly, "schedule-closure:create", HttpStatusCode.Created) { r ->
        val ctx = requestContext()
        val body = receiveBody<ClosureBody>()
        val id = schedule.addClosure(ctx, BranchId(r.branch), Span(body.from, body.to), body.reason)
        call.respond(HttpStatusCode.Created, IdBody(id.value))
    }.documented<ClosureCreateResource>(
        "createClosure", typeOf<IdBody>(), typeOf<ClosureBody>(), HttpStatusCode.Created,
    )
    delete<ClosureResource>(staffOnly, "schedule-closure:delete", HttpStatusCode.NoContent) { r ->
        val ctx = requestContext()
        schedule.removeClosure(ctx, BranchId(r.branch), ClosureId(r.closure))
        call.respond(HttpStatusCode.NoContent)
    }.documented<ClosureResource>("deleteClosure", status = HttpStatusCode.NoContent)
    scheduleReads(schedule, advisors)
    advisorRoutes(schedule, advisors)
}

/** Manager reads for the schedule screen: closures, advisors and one advisor's shifts in a window. */
private fun Route.scheduleReads(schedule: ScheduleService, advisors: AdvisorService) {
    get<ClosuresResource>(staffOnly, "schedule-closure:list") { r ->
        val ctx = requestContext()
        val closures = schedule.closures(ctx, BranchId(r.branch), Span(r.from, r.to), r.page, r.size)
        call.respond(closures.map { it.toResponse() })
    }.documented<ClosuresResource>("listClosures", typeOf<PageResponse<ClosureResponse>>())
    get<AdvisorsResource>(staffOnly, "schedule-advisor:list") { r ->
        val ctx = requestContext()
        call.respond(advisors.advisors(ctx, BranchId(r.branch), r.page, r.size).map { it.toResponse() })
    }.documented<AdvisorsResource>("listAdvisors", typeOf<PageResponse<AdvisorResponse>>())
    get<ShiftsResource>(staffOnly, "schedule-shift:list") { r ->
        val ctx = requestContext()
        val shifts = schedule.shifts(ctx, BranchId(r.branch), AdvisorId(r.advisor), Span(r.from, r.to), r.page, r.size)
        call.respond(shifts.map { it.toResponse() })
    }.documented<ShiftsResource>("listShifts", typeOf<PageResponse<ShiftResponse>>())
}
