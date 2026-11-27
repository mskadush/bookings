package booking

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
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The version the client read. */
@Serializable
class VersionBody(val version: Int)

/** A new start time for a booking. */
@Serializable
class RescheduleBody(val version: Int, val start: String)

/** COMPLETED or NO_SHOW. */
@Serializable
class StatusBody(val version: Int, val status: String)

/** The customer's own bookings: cancel and reschedule, each with the version read. */
fun Route.customerChangeRoutes(db: Db, clock: Clock) {
    post("/bookings/{id}/cancel") {
        val who = call.caller()
        val id = call.uuid("id")
        val body = call.receive<VersionBody>()
        val actor = Actor("customer:${who.subject}", who.subject)
        call.respond(blocking { db.cancel(id, body.version, actor) })
    }
    post("/bookings/{id}/reschedule") {
        val who = call.caller()
        val id = call.uuid("id")
        val body = call.receive<RescheduleBody>()
        val start = Instant.parse(body.start)
        val actor = Actor("customer:${who.subject}", who.subject)
        call.respond(blocking { db.reschedule(clock, id, body.version, start, actor) })
    }
}

// The branch comes from the booking row, never from the request.
private suspend fun ApplicationCall.staffActor(db: Db, clock: Clock, bookingId: UUID): Actor =
    Actor("staff:${staffFor(db, clock, blocking { db.branchOf(bookingId) }).subject}")

/** Staff routes for bookings and the live calendar. */
fun Route.staffBookingRoutes(db: Db, clock: Clock, events: BranchEvents) {
    post("/staff/bookings/{id}/cancel") {
        val id = call.uuid("id")
        val actor = call.staffActor(db, clock, id)
        val body = call.receive<VersionBody>()
        call.respond(blocking { db.cancel(id, body.version, actor) })
    }
    post("/staff/bookings/{id}/status") {
        val id = call.uuid("id")
        val actor = call.staffActor(db, clock, id)
        val body = call.receive<StatusBody>()
        call.respond(blocking { db.finish(clock, id, body.version, body.status, actor) })
    }
    get("/staff/branches/{id}/calendar") {
        val branchId = call.uuid("id")
        call.staffFor(db, clock, branchId)
        val requested = call.parameters["day"]?.let { LocalDate.parse(it) }
        call.respond(
            db.reading {
                val day = requested ?: LocalDate.now(clock.withZone(branchInfo(branchId).zone))
                Bookings.selectAll()
                    .where { (Bookings.branchId eq branchId) and (Bookings.localDate eq day) }
                    .orderBy(Bookings.period to SortOrder.ASC, Bookings.id to SortOrder.ASC)
                    .map { it.booking() }
            },
        )
    }
    get("/staff/branches/{id}/events") {
        val branchId = call.uuid("id")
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
