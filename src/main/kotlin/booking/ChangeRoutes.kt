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
import java.time.Clock
import java.time.Instant
import java.time.LocalDate

private const val DAY_SQL = """
    SELECT id, branch_id, advisor_id, type_id, lower(period) AS lo, upper(period) AS hi, local_date, status, version
    FROM booking WHERE branch_id = ? AND local_date = ? ORDER BY lower(period), id"""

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
        val id = call.long("id")
        val body = call.receive<VersionBody>()
        val actor = Actor("customer:${who.subject}", who.subject)
        call.respond(blocking { db.cancel(id, body.version, actor) })
    }
    post("/bookings/{id}/reschedule") {
        val who = call.caller()
        val id = call.long("id")
        val body = call.receive<RescheduleBody>()
        val start = Instant.parse(body.start)
        val actor = Actor("customer:${who.subject}", who.subject)
        call.respond(blocking { db.reschedule(clock, id, body.version, start, actor) })
    }
}

// The branch comes from the booking row, never from the request.
private suspend fun ApplicationCall.staffActor(db: Db, clock: Clock, bookingId: Long): Actor =
    Actor("staff:${staffFor(db, clock, blocking { db.branchOf(bookingId) }).subject}")

/** Staff routes for bookings and the live calendar. */
fun Route.staffBookingRoutes(db: Db, clock: Clock, events: BranchEvents) {
    post("/staff/bookings/{id}/cancel") {
        val id = call.long("id")
        val actor = call.staffActor(db, clock, id)
        val body = call.receive<VersionBody>()
        call.respond(blocking { db.cancel(id, body.version, actor) })
    }
    post("/staff/bookings/{id}/status") {
        val id = call.long("id")
        val actor = call.staffActor(db, clock, id)
        val body = call.receive<StatusBody>()
        call.respond(blocking { db.finish(clock, id, body.version, body.status, actor) })
    }
    get("/staff/branches/{id}/calendar") {
        val branchId = call.long("id")
        call.staffFor(db, clock, branchId)
        val requested = call.parameters["day"]?.let { LocalDate.parse(it) }
        call.respond(
            db.reading { c ->
                val day = requested ?: LocalDate.now(clock.withZone(c.branchInfo(branchId).zone))
                c.query(DAY_SQL, branchId, day) { it.booking() }
            },
        )
    }
    get("/staff/branches/{id}/events") {
        val branchId = call.long("id")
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
