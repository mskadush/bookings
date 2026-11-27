package booking.modules.booking.outbound.persistence

import booking.models.BookingId
import booking.modules.booking.outbound.persistence.models.Outbox
import org.jetbrains.exposed.v1.jdbc.insert

/** Queues one mail for the outbox worker, in the change's own transaction. */
internal fun BranchTx.insertOutbox(bookingId: BookingId, name: String, version: Int, payload: String) {
    Outbox.insert {
        it[Outbox.bookingId] = bookingId.value
        it[event] = name
        it[Outbox.version] = version
        it[Outbox.payload] = payload
    }
}
