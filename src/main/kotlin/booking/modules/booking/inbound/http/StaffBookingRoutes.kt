package booking.modules.booking.inbound.http

import booking.models.BookingId
import booking.models.BranchId
import booking.modules.booking.domain.BookingChangeService
import booking.modules.booking.domain.BranchEventsService
import booking.modules.booking.domain.CalendarService
import booking.modules.booking.domain.StaffAccessService
import booking.modules.booking.domain.models.BookingOperation
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.inbound.http.models.BookingResponse
import booking.modules.booking.inbound.http.models.StatusBody
import booking.modules.booking.inbound.http.models.VersionBody
import booking.modules.booking.inbound.http.models.toResponse
import booking.modules.booking.inbound.http.resources.CalendarResource
import booking.modules.booking.inbound.http.resources.EventsResource
import booking.modules.booking.inbound.http.resources.StaffCancelResource
import booking.modules.booking.inbound.http.resources.StaffStatusResource
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import za.skadush.framework.context.RequestContext
import za.skadush.framework.http.Access
import za.skadush.framework.http.SseEvent
import za.skadush.framework.http.get
import za.skadush.framework.http.post
import za.skadush.framework.http.receiveBody
import za.skadush.framework.http.requestContext
import za.skadush.framework.http.sse
import za.skadush.framework.models.PageResponse
import kotlin.reflect.typeOf

// The branch comes from the booking row, never from the request.
private suspend fun RoutingContext.changeContext(
    access: StaffAccessService,
    policies: BranchPolicies,
    bookingId: BookingId,
    op: BookingOperation,
): RequestContext {
    val ctx = requestContext()
    policies.change.check(ctx, access.branchOfBooking(bookingId), op)
    return ctx
}

/** Staff routes for bookings and the live calendar. */
fun Route.staffBookingRoutes(
    access: StaffAccessService,
    policies: BranchPolicies,
    calendar: CalendarService,
    events: BranchEventsService,
    changes: BookingChangeService,
) {
    post<StaffCancelResource>(Access.Policy(policies.change), "staff-booking:cancel") { r ->
        val id = BookingId(r.booking)
        val ctx = changeContext(access, policies, id, Operations.StaffBookingCancel)
        call.respond(changes.cancel(ctx, id, receiveBody<VersionBody>().version).toResponse())
    }.documented<StaffCancelResource>("cancelStaffBooking", typeOf<BookingResponse>(), typeOf<VersionBody>())
    post<StaffStatusResource>(Access.Policy(policies.change), "staff-booking:status") { r ->
        val id = BookingId(r.booking)
        val ctx = changeContext(access, policies, id, Operations.StaffBookingStatus)
        val body = receiveBody<StatusBody>()
        call.respond(changes.finish(ctx, id, body.version, body.status).toResponse())
    }.documented<StaffStatusResource>("setStaffBookingStatus", typeOf<BookingResponse>(), typeOf<StatusBody>())
    get<CalendarResource>(Access.Policy(policies.view), "staff-calendar:read") { r ->
        val branchId = BranchId(r.branch)
        policies.view.check(requestContext(), branchId, Operations.StaffCalendarRead)
        call.respond(calendar.day(branchId, r.day).paged(r.page, r.size) { it.toResponse() })
    }.documented<CalendarResource>("getCalendar", typeOf<PageResponse<BookingResponse>>())
    sse<EventsResource>(Access.Policy(policies.view), "staff-events:stream") { r ->
        val branchId = BranchId(r.branch)
        policies.view.check(requestContext(), branchId, Operations.StaffEventsStream)
        // the stream opens with a named event so the response headers go out before the first change
        flow {
            emit(SseEvent(event = "open"))
            emitAll(events.events(branchId).map { SseEvent(data = it) })
        }
    }.documented<EventsResource>("streamBranchEvents", eventStream = true)
}
