package booking.modules.booking.inbound.http

import booking.modules.booking.domain.cancel
import booking.modules.booking.domain.confirm
import booking.modules.booking.domain.models.Actor
import booking.modules.booking.domain.reschedule
import booking.modules.booking.inbound.http.models.ConfirmRequest
import booking.modules.booking.inbound.http.models.RescheduleBody
import booking.modules.booking.inbound.http.models.VersionBody
import booking.modules.booking.outbound.persistence.blocking
import booking.platform.infrastructure.auth.caller
import booking.platform.infrastructure.ktor.uuid
import booking.platform.infrastructure.persistence.Db
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import org.jetbrains.exposed.v1.core.and
import java.time.Clock
import java.time.Instant

/** `POST /bookings`: a replayed confirm answers 201 with the original booking. */
fun Route.confirmRoute(db: Db, clock: Clock) {
    post("/bookings") {
        val who = call.caller()
        val req = call.receive<ConfirmRequest>()
        call.respond(HttpStatusCode.Created, blocking { db.confirm(clock, who, req) })
    }
}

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
