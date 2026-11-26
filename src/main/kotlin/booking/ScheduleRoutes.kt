package booking

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime

/** Opening hours of one weekday, as local `HH:mm`. */
@Serializable
class HoursBody(val open: String, val close: String)

/** A closure, shift or leave. [kind] is read only for shifts. */
@Serializable
class SpanBody(val from: String, val to: String, val reason: String = "", val kind: String = "SHIFT")

/** The advisor's on/off switch. */
@Serializable
class ActiveBody(val active: Boolean)

/** The id of a created row. */
@Serializable
class IdBody(val id: Long)

private suspend fun <T> ApplicationCall.write(db: Db, clock: Clock, block: BranchTx.() -> T): T {
    val branchId = long("id")
    staffFor(db, clock, branchId, manager = true)
    return blocking { db.inBranchTx(branchId, LockMode.EXCLUSIVE, block) }
}

private fun SpanBody.span() = Span(Instant.parse(from), Instant.parse(to))

/** Manager routes that change a schedule. Each runs under the exclusive branch lock, then reconciles bookings. */
fun Route.scheduleRoutes(db: Db, clock: Clock) {
    route("/staff/branches/{id}") {
        put("/opening-hours/{dow}") {
            val body = call.receive<HoursBody>()
            val day = DayOfWeek.of(call.long("dow").toInt())
            val hours = Hours(LocalTime.parse(body.open), LocalTime.parse(body.close))
            call.write(db, clock) { putOpeningHours(day, hours) }
            call.respond(HttpStatusCode.NoContent)
        }
        post("/closures") {
            val body = call.receive<SpanBody>()
            val id = call.write(db, clock) {
                addClosure(body.span(), body.reason).also { reconcile(clock.instant(), within = body.span()) }
            }
            call.respond(HttpStatusCode.Created, IdBody(id))
        }
        delete("/closures/{closure}") {
            val closureId = call.long("closure")
            call.write(db, clock) { removeClosure(closureId) }
            call.respond(HttpStatusCode.NoContent)
        }
        advisorRoutes(db, clock)
    }
}

private fun Route.advisorRoutes(db: Db, clock: Clock) {
    route("/advisors/{advisor}") {
        post("/shifts") {
            val body = call.receive<SpanBody>()
            val advisorId = call.long("advisor")
            val kind = ShiftKind.valueOf(body.kind)
            val id = call.write(db, clock) {
                addShift(advisorId, body.span(), kind).also { reconcile(clock.instant(), advisorId) }
            }
            call.respond(HttpStatusCode.Created, IdBody(id))
        }
        delete("/shifts/{shift}") {
            val advisorId = call.long("advisor")
            val shiftId = call.long("shift")
            call.write(db, clock) {
                removeShift(advisorId, shiftId)
                reconcile(clock.instant(), advisorId)
            }
            call.respond(HttpStatusCode.NoContent)
        }
        put("/skills/{skill}") {
            val advisorId = call.long("advisor")
            val skillId = call.long("skill")
            call.write(db, clock) { grantSkill(advisorId, skillId) }
            call.respond(HttpStatusCode.NoContent)
        }
        delete("/skills/{skill}") {
            val advisorId = call.long("advisor")
            val skillId = call.long("skill")
            call.write(db, clock) {
                revokeSkill(advisorId, skillId)
                reconcile(clock.instant(), advisorId)
            }
            call.respond(HttpStatusCode.NoContent)
        }
        put("/active") {
            val body = call.receive<ActiveBody>()
            val advisorId = call.long("advisor")
            call.write(db, clock) {
                setActive(advisorId, body.active)
                reconcile(clock.instant(), advisorId)
            }
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
