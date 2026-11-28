package booking.modules.booking.inbound.http

import booking.models.AdvisorId
import booking.models.BranchId
import booking.models.ClosureId
import booking.modules.booking.domain.AdvisorService
import booking.modules.booking.domain.ScheduleService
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
import booking.platform.infrastructure.ktor.Request
import booking.platform.infrastructure.ktor.rest
import booking.platform.infrastructure.ktor.restBody
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import za.skadush.framework.http.EndpointDefiner
import za.skadush.framework.models.PageResponse

/**
 * Manager routes that change a schedule. Each service call takes the exclusive branch lock, writes, then reconciles
 * the bookings the change displaces.
 *
 * - `PUT hours/{weekday}`: replaces the day's opening hours.
 * - `POST closures`: adds a closure over a span of the branch's days.
 * - `DELETE closures/{closure}`: removes it.
 */
fun Route.scheduleRoutes(schedule: ScheduleService, advisors: AdvisorService, define: EndpointDefiner) {
    val putHours = define.staff<Request<HoursResource, HoursBody>, Unit>(Operations.HoursPut) { ctx, r ->
        schedule.setOpeningHours(ctx, BranchId(r.resource.branch), r.resource.weekday, Hours(r.body.open, r.body.close))
    }
    val createClosure = define.staff<Request<ClosureCreateResource, ClosureBody>, IdBody>(
        Operations.ClosureCreate,
    ) { ctx, r ->
        val id = schedule.addClosure(ctx, BranchId(r.resource.branch), Span(r.body.from, r.body.to), r.body.reason)

        IdBody(id.value)
    }
    val deleteClosure = define.staff<ClosureResource, Unit>(Operations.ClosureDelete) { ctx, r ->
        schedule.removeClosure(ctx, BranchId(r.branch), ClosureId(r.closure))
    }

    restBody(HttpMethod.Put, serviceChecks, putHours, HttpStatusCode.NoContent)
    restBody(HttpMethod.Post, serviceChecks, createClosure, HttpStatusCode.Created)
    rest(HttpMethod.Delete, serviceChecks, deleteClosure, HttpStatusCode.NoContent)
    scheduleReads(schedule, advisors, define)
    advisorRoutes(schedule, advisors, define)
}

/** Manager reads for the schedule screen: closures, advisors and one advisor's shifts in a window. */
private fun Route.scheduleReads(schedule: ScheduleService, advisors: AdvisorService, define: EndpointDefiner) {
    val closures = define.staff<ClosuresResource, PageResponse<ClosureResponse>>(Operations.ClosureList) { ctx, r ->
        schedule.closures(ctx, BranchId(r.branch), Span(r.from, r.to), r.page, r.size).map { it.toResponse() }
    }
    val advisorList = define.staff<AdvisorsResource, PageResponse<AdvisorResponse>>(Operations.AdvisorList) { ctx, r ->
        advisors.advisors(ctx, BranchId(r.branch), r.page, r.size).map { it.toResponse() }
    }
    val shifts = define.staff<ShiftsResource, PageResponse<ShiftResponse>>(Operations.ShiftList) { ctx, r ->
        val span = Span(r.from, r.to)

        schedule.shifts(ctx, BranchId(r.branch), AdvisorId(r.advisor), span, r.page, r.size).map { it.toResponse() }
    }

    rest(HttpMethod.Get, serviceChecks, closures)
    rest(HttpMethod.Get, serviceChecks, advisorList)
    rest(HttpMethod.Get, serviceChecks, shifts)
}
