package booking.modules.booking.inbound.http

import booking.models.BookingId
import booking.modules.booking.domain.cancel
import booking.modules.booking.domain.confirm
import booking.modules.booking.domain.reschedule
import booking.modules.booking.inbound.http.models.ConfirmRequest
import booking.modules.booking.inbound.http.models.RescheduleBody
import booking.modules.booking.inbound.http.models.VersionBody
import booking.modules.booking.outbound.persistence.blocking
import booking.platform.infrastructure.auth.CUSTOMER
import booking.platform.infrastructure.auth.customerEmail
import booking.platform.infrastructure.auth.requestContext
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
        val ctx = call.requestContext(CUSTOMER)
        val req = call.receive<ConfirmRequest>()
        call.respond(HttpStatusCode.Created, blocking { db.confirm(clock, ctx, call.customerEmail(), req) })
    }
}

/** The customer's own bookings: cancel and reschedule, each with the version read. */
fun Route.customerChangeRoutes(db: Db, clock: Clock) {
    post("/bookings/{id}/cancel") {
        val ctx = call.requestContext(CUSTOMER)
        val id = BookingId(call.uuid("id"))
        val body = call.receive<VersionBody>()
        call.respond(blocking { db.cancel(ctx, id, body.version) })
    }
    post("/bookings/{id}/reschedule") {
        val ctx = call.requestContext(CUSTOMER)
        val id = BookingId(call.uuid("id"))
        val body = call.receive<RescheduleBody>()
        val start = Instant.parse(body.start)
        call.respond(blocking { db.reschedule(ctx, clock, id, body.version, start) })
    }
}
