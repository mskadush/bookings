package booking.modules.booking.inbound.http

import booking.models.BookingId
import booking.models.BranchId
import booking.modules.booking.domain.BookingChangeService
import booking.modules.booking.domain.BranchEventsService
import booking.modules.booking.domain.CalendarService
import booking.modules.booking.domain.StaffAccessService
import booking.modules.booking.domain.models.BookingOperation
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.inbound.http.models.StatusBody
import booking.modules.booking.inbound.http.models.VersionBody
import booking.platform.infrastructure.auth.STAFF
import booking.platform.infrastructure.auth.requestContext
import booking.platform.infrastructure.ktor.uuid
import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.cacheControl
import io.ktor.server.response.respond
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import za.skadush.framework.context.RequestContext
import java.time.LocalDate

// The branch comes from the booking row, never from the request.
private suspend fun ApplicationCall.staffContext(
    access: StaffAccessService,
    bookingId: BookingId,
    op: BookingOperation,
): RequestContext {
    staffFor(access, access.branchOfBooking(bookingId), op)
    return requestContext(STAFF)
}

/** Staff routes for bookings and the live calendar. */
fun Route.staffBookingRoutes(
    access: StaffAccessService,
    calendar: CalendarService,
    events: BranchEventsService,
    changes: BookingChangeService,
) {
    post("/staff/bookings/{id}/cancel") {
        val id = BookingId(call.uuid("id"))
        val ctx = call.staffContext(access, id, Operations.StaffBookingCancel)
        val body = call.receive<VersionBody>()
        call.respond(changes.cancel(ctx, id, body.version))
    }
    post("/staff/bookings/{id}/status") {
        val id = BookingId(call.uuid("id"))
        val ctx = call.staffContext(access, id, Operations.StaffBookingStatus)
        val body = call.receive<StatusBody>()
        call.respond(changes.finish(ctx, id, body.version, body.status))
    }
    get("/staff/branches/{id}/calendar") {
        val branchId = BranchId(call.uuid("id"))
        call.staffFor(access, branchId, Operations.StaffCalendarRead)
        val requested = call.parameters["day"]?.let { LocalDate.parse(it) }
        call.respond(calendar.day(branchId, requested))
    }
    get("/staff/branches/{id}/events") {
        val branchId = BranchId(call.uuid("id"))
        call.staffFor(access, branchId, Operations.StaffEventsStream)
        val stream = events.events(branchId)
        call.response.cacheControl(CacheControl.NoCache(null))
        call.respondTextWriter(ContentType.Text.EventStream) {
            write(": open\n\n")
            flush()
            stream.collect {
                write("data: $it\n\n")
                flush()
            }
        }
    }
}
