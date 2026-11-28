package booking.modules.booking.inbound.http

import booking.models.BookingId
import booking.models.BranchId
import booking.modules.booking.domain.BookingChangeService
import booking.modules.booking.domain.BranchEventsService
import booking.modules.booking.domain.CalendarService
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
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import za.skadush.framework.http.SseEvent
import za.skadush.framework.http.get
import za.skadush.framework.http.post
import za.skadush.framework.http.receiveBody
import za.skadush.framework.http.requestContext
import za.skadush.framework.http.sse
import za.skadush.framework.models.PageResponse
import kotlin.reflect.typeOf

/** Staff routes for bookings and the live calendar. The services ask the authorizer, with the branch they load. */
fun Route.staffBookingRoutes(calendar: CalendarService, events: BranchEventsService, changes: BookingChangeService) {
    post<StaffCancelResource>(staffOnly, "staff-booking:cancel") { r ->
        val body = receiveBody<VersionBody>()
        call.respond(changes.cancel(requestContext(), BookingId(r.booking), body.version).toResponse())
    }.documented<StaffCancelResource>("cancelStaffBooking", typeOf<BookingResponse>(), typeOf<VersionBody>())
    post<StaffStatusResource>(staffOnly, "staff-booking:status") { r ->
        val body = receiveBody<StatusBody>()
        call.respond(changes.finish(requestContext(), BookingId(r.booking), body.version, body.status).toResponse())
    }.documented<StaffStatusResource>("setStaffBookingStatus", typeOf<BookingResponse>(), typeOf<StatusBody>())
    get<CalendarResource>(staffOnly, "staff-calendar:read") { r ->
        val page = calendar.day(requestContext(), BranchId(r.branch), r.day, r.page, r.size)
        call.respond(page.map { it.toResponse() })
    }.documented<CalendarResource>("getCalendar", typeOf<PageResponse<BookingResponse>>())
    sse<EventsResource>(staffOnly, "staff-events:stream") { r ->
        val stream = events.events(requestContext(), BranchId(r.branch))

        // the stream opens with a named event so the response headers go out before the first change
        flow {
            emit(SseEvent(event = "open"))
            emitAll(stream.map { SseEvent(data = it) })
        }
    }.documented<EventsResource>("streamBranchEvents", eventStream = true)
}
