package booking.modules.booking.inbound.http

import booking.models.AdvisorId
import booking.models.BranchId
import booking.modules.booking.domain.AdvisorService
import booking.modules.booking.domain.ScheduleService
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.domain.models.Span
import booking.modules.booking.inbound.http.models.AdvisorResponse
import booking.modules.booking.inbound.http.models.OpeningSpanBody
import booking.modules.booking.inbound.http.models.OpeningSpanResponse
import booking.modules.booking.inbound.http.models.ShiftResponse
import booking.modules.booking.inbound.http.models.toSpans
import booking.modules.booking.inbound.http.models.toResponse
import booking.modules.booking.inbound.http.resources.AdvisorsResource
import booking.modules.booking.inbound.http.resources.HoursPutResource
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
 * - `PUT opening-hours`: a list of dated UTC spans; replaces every stored span inside the window from the earliest
 *   `from` to the latest `to`. A closure is a missing or shorter span.
 */
fun Route.scheduleRoutes(schedule: ScheduleService, advisors: AdvisorService, define: EndpointDefiner) {
    val putHours = define.staff<Request<HoursPutResource, List<OpeningSpanBody>>, Unit>(Operations.HoursPut) { ctx, r ->
        schedule.setOpeningHours(ctx, BranchId(r.resource.branch), r.body.toSpans())
    }

    restBody(HttpMethod.Put, serviceChecks, putHours, HttpStatusCode.NoContent)
    scheduleReads(schedule, advisors, define)
    advisorRoutes(schedule, advisors, define)
}

/** Manager reads for the schedule screen: opening spans, advisors and one advisor's shifts in a window. */
private fun Route.scheduleReads(schedule: ScheduleService, advisors: AdvisorService, define: EndpointDefiner) {
    val hours = define.staff<HoursResource, PageResponse<OpeningSpanResponse>>(Operations.HoursList) { ctx, r ->
        schedule.openingHours(ctx, BranchId(r.branch), Span(r.from, r.to), r.page, r.size).map { it.toResponse() }
    }
    val advisorList = define.staff<AdvisorsResource, PageResponse<AdvisorResponse>>(Operations.AdvisorList) { ctx, r ->
        advisors.advisors(ctx, BranchId(r.branch), r.page, r.size).map { it.toResponse() }
    }
    val shifts = define.staff<ShiftsResource, PageResponse<ShiftResponse>>(Operations.ShiftList) { ctx, r ->
        val span = Span(r.from, r.to)

        schedule.shifts(ctx, BranchId(r.branch), AdvisorId(r.advisor), span, r.page, r.size).map { it.toResponse() }
    }

    rest(HttpMethod.Get, serviceChecks, hours)
    rest(HttpMethod.Get, serviceChecks, advisorList)
    rest(HttpMethod.Get, serviceChecks, shifts)
}
