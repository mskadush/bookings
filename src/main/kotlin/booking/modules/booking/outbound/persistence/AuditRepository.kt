package booking.modules.booking.outbound.persistence

import booking.models.BookingId
import booking.modules.booking.outbound.persistence.models.Audit
import org.jetbrains.exposed.v1.jdbc.insert

/** Records who changed a booking and how, in the change's own transaction. */
internal fun BranchTx.insertAudit(bookingId: BookingId, who: String, what: String) {
    Audit.insert {
        it[Audit.bookingId] = bookingId.value
        it[Audit.who] = who
        it[Audit.what] = what
    }
}
