package booking.modules.booking.inbound.http

import booking.models.BookingId
import booking.models.BranchId
import booking.modules.booking.domain.cancel
import booking.modules.booking.domain.finish
import booking.modules.booking.inbound.http.models.StatusBody
import booking.modules.booking.inbound.http.models.VersionBody
import booking.modules.booking.outbound.events.BranchNotificationSource
import booking.modules.booking.outbound.persistence.blocking
import booking.modules.booking.outbound.persistence.booking
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.branchOf
import booking.modules.booking.outbound.persistence.models.Bookings
import booking.modules.booking.outbound.persistence.reading
import booking.platform.infrastructure.auth.STAFF
import booking.platform.infrastructure.auth.requestContext
import booking.platform.infrastructure.ktor.uuid
import booking.platform.infrastructure.persistence.Db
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
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import za.skadush.framework.context.RequestContext
import java.time.Clock
import java.time.LocalDate

// The branch comes from the booking row, never from the request.
private suspend fun ApplicationCall.staffContext(db: Db, clock: Clock, bookingId: BookingId): RequestContext {
    staffFor(db, clock, blocking { db.branchOf(bookingId) })
    return requestContext(STAFF)
}

/** Staff routes for bookings and the live calendar. */
fun Route.staffBookingRoutes(db: Db, clock: Clock, events: BranchNotificationSource) {
    post("/staff/bookings/{id}/cancel") {
        val id = BookingId(call.uuid("id"))
        val ctx = call.staffContext(db, clock, id)
        val body = call.receive<VersionBody>()
        call.respond(blocking { db.cancel(ctx, id, body.version) })
    }
    post("/staff/bookings/{id}/status") {
        val id = BookingId(call.uuid("id"))
        val ctx = call.staffContext(db, clock, id)
        val body = call.receive<StatusBody>()
        call.respond(blocking { db.finish(ctx, clock, id, body.version, body.status) })
    }
    get("/staff/branches/{id}/calendar") {
        val branchId = BranchId(call.uuid("id"))
        call.staffFor(db, clock, branchId)
        val requested = call.parameters["day"]?.let { LocalDate.parse(it) }
        call.respond(
            db.reading {
                val day = requested ?: LocalDate.now(clock.withZone(branchInfo(branchId).zone))
                Bookings.selectAll()
                    .where { (Bookings.branchId eq branchId.value) and (Bookings.localDate eq day) }
                    .orderBy(Bookings.period to SortOrder.ASC, Bookings.id to SortOrder.ASC)
                    .map { it.booking() }
            },
        )
    }
    get("/staff/branches/{id}/events") {
        val branchId = BranchId(call.uuid("id"))
        call.staffFor(db, clock, branchId)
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
