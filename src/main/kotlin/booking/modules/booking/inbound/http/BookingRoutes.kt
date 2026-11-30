package booking.modules.booking.inbound.http

import booking.models.BookingId
import booking.modules.booking.domain.BookingChangeService
import booking.modules.booking.domain.BookingConfirmService
import booking.modules.booking.domain.models.ConfirmRequest
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.inbound.http.models.BookingResponse
import booking.modules.booking.inbound.http.models.RescheduleBody
import booking.modules.booking.inbound.http.models.VersionBody
import booking.modules.booking.inbound.http.models.toResponse
import booking.modules.booking.inbound.http.resources.CancelResource
import booking.modules.booking.inbound.http.resources.ConfirmResource
import booking.modules.booking.inbound.http.resources.RescheduleResource
import booking.platform.infrastructure.ktor.Request
import booking.platform.infrastructure.ktor.restBody
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import za.skadush.framework.http.EndpointDefiner

/**
 * `POST /bookings`: a replayed confirm answers 201 with the original booking. The service takes the branch lock
 * shared and the customer row for update (creating it on first sight), checks the slot, then inserts the booking, its
 * outbox row and the audit row in one transaction.
 */
fun Route.confirmRoute(confirm: BookingConfirmService, define: EndpointDefiner) {
    val create = define.customer<Request<ConfirmResource, ConfirmRequest>, BookingResponse>(
        Operations.BookingConfirm,
    ) { ctx, r ->
        confirm.confirm(ctx, r.email(), r.body).toResponse()
    }

    restBody(HttpMethod.Post, customers, create, HttpStatusCode.Created)
}

/**
 * The customer's own bookings: cancel and reschedule, each with the version read. The service loads the booking,
 * takes the shared lock of its branch, checks the owner and the version, then writes the change and its outbox row.
 */
fun Route.customerChangeRoutes(changes: BookingChangeService, define: EndpointDefiner) {
    val cancel = define.customer<Request<CancelResource, VersionBody>, BookingResponse>(
        Operations.BookingCancel,
    ) { ctx, r ->
        changes.cancel(ctx, BookingId(r.resource.booking), r.body.version).toResponse()
    }
    val reschedule = define.customer<Request<RescheduleResource, RescheduleBody>, BookingResponse>(
        Operations.BookingReschedule,
    ) { ctx, r ->
        changes.reschedule(ctx, BookingId(r.resource.booking), r.body.version, r.body.start).toResponse()
    }

    restBody(HttpMethod.Post, customers, cancel)
    restBody(HttpMethod.Post, customers, reschedule)
}
