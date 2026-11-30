package booking.modules.booking.inbound.http

import booking.models.BookingId
import booking.models.BranchId
import booking.modules.booking.domain.BookingChangeService
import booking.modules.booking.domain.BranchEventsService
import booking.modules.booking.domain.CalendarService
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.domain.models.Span
import booking.modules.booking.inbound.http.models.BookingResponse
import booking.modules.booking.inbound.http.models.StatusBody
import booking.modules.booking.inbound.http.models.VersionBody
import booking.modules.booking.inbound.http.models.toResponse
import booking.modules.booking.inbound.http.resources.CalendarResource
import booking.modules.booking.inbound.http.resources.EventsResource
import booking.modules.booking.inbound.http.resources.StaffCancelResource
import booking.modules.booking.inbound.http.resources.StaffStatusResource
import booking.platform.infrastructure.ktor.Request
import booking.platform.infrastructure.ktor.rest
import booking.platform.infrastructure.ktor.restBody
import booking.platform.infrastructure.ktor.stream
import io.ktor.http.HttpMethod
import io.ktor.server.routing.Route
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import za.skadush.framework.http.EndpointDefiner
import za.skadush.framework.http.SseEvent
import za.skadush.framework.models.PageResponse

/**
 * Staff routes for bookings and the live calendar. The services ask the authorizer, with the branch they load.
 *
 * - `POST` cancel and status: load the booking, take its shared branch lock, check the version, write the change and
 *   its outbox row in one transaction.
 * - `GET` calendar: one page of the branch's bookings that overlap `from` to `to`, read without a lock.
 * - `GET` events: the branch's change stream, fed by the branch NOTIFY that `pgListen` delivers, with a RESYNC
 *   frame on every (re)connect.
 */
fun Route.staffBookingRoutes(
    calendar: CalendarService,
    events: BranchEventsService,
    changes: BookingChangeService,
    define: EndpointDefiner,
) {
    val cancel = define.staff<Request<StaffCancelResource, VersionBody>, BookingResponse>(
        Operations.StaffBookingCancel,
    ) { ctx, r ->
        changes.staffCancel(ctx, BookingId(r.resource.booking), r.body.version).toResponse()
    }
    val status = define.staff<Request<StaffStatusResource, StatusBody>, BookingResponse>(
        Operations.StaffBookingStatus,
    ) { ctx, r ->
        changes.finish(ctx, BookingId(r.resource.booking), r.body.version, r.body.status).toResponse()
    }
    val window = define.staff<CalendarResource, PageResponse<BookingResponse>>(Operations.StaffCalendarRead) { ctx, r ->
        calendar.bookings(ctx, BranchId(r.branch), Span(r.from, r.to), r.page, r.size).map { it.toResponse() }
    }
    val branchStream = define.staff<EventsResource, Flow<SseEvent>>(Operations.StaffEventsStream) { ctx, r ->
        val changesOfBranch = events.events(ctx, BranchId(r.branch))

        // the stream opens with a named event so the response headers go out before the first change
        flow {
            emit(SseEvent(event = "open"))
            emitAll(changesOfBranch.map { SseEvent(data = it) })
        }
    }

    restBody(HttpMethod.Post, serviceChecks, cancel)
    restBody(HttpMethod.Post, serviceChecks, status)
    rest(HttpMethod.Get, serviceChecks, window)
    stream(serviceChecks, branchStream)
}
