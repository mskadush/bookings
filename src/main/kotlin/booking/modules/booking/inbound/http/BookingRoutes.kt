package booking.modules.booking.inbound.http

import booking.models.BookingId
import booking.modules.booking.domain.BookingChangeService
import booking.modules.booking.domain.BookingConfirmService
import booking.modules.booking.inbound.http.models.BookingResponse
import booking.modules.booking.inbound.http.models.ConfirmRequest
import booking.modules.booking.inbound.http.models.RescheduleBody
import booking.modules.booking.inbound.http.models.VersionBody
import booking.modules.booking.inbound.http.models.toResponse
import booking.modules.booking.inbound.http.resources.CancelResource
import booking.modules.booking.inbound.http.resources.ConfirmResource
import booking.modules.booking.inbound.http.resources.RescheduleResource
import booking.platform.infrastructure.auth.customerEmail
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import za.skadush.framework.http.post
import za.skadush.framework.http.receiveBody
import za.skadush.framework.http.requestContext
import kotlin.reflect.typeOf

/** `POST /bookings`: a replayed confirm answers 201 with the original booking. */
fun Route.confirmRoute(confirm: BookingConfirmService) {
    post<ConfirmResource>(customers, "booking:create", HttpStatusCode.Created) {
        val req = receiveBody<ConfirmRequest>()
        call.respond(HttpStatusCode.Created, confirm.confirm(requestContext(), call.customerEmail(), req).toResponse())
    }.documented<ConfirmResource>(
        "confirmBooking", typeOf<BookingResponse>(), typeOf<ConfirmRequest>(), HttpStatusCode.Created,
    )
}

/** The customer's own bookings: cancel and reschedule, each with the version read. */
fun Route.customerChangeRoutes(changes: BookingChangeService) {
    post<CancelResource>(customers, "booking:cancel") { r ->
        val body = receiveBody<VersionBody>()
        call.respond(changes.cancel(requestContext(), BookingId(r.booking), body.version).toResponse())
    }.documented<CancelResource>("cancelBooking", typeOf<BookingResponse>(), typeOf<VersionBody>())
    post<RescheduleResource>(customers, "booking:reschedule") { r ->
        val body = receiveBody<RescheduleBody>()
        call.respond(changes.reschedule(requestContext(), BookingId(r.booking), body.version, body.start).toResponse())
    }.documented<RescheduleResource>("rescheduleBooking", typeOf<BookingResponse>(), typeOf<RescheduleBody>())
}
