package booking.modules.booking.outbound.events

import booking.modules.booking.domain.models.BookingEvent
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.insertAudit
import booking.modules.booking.outbound.persistence.insertOutbox
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager

/** Mail (when the event asks for it), audit and NOTIFY for one change, in the change's own transaction. */
class BookingEventPublisher {
    fun publish(tx: BranchTx, event: BookingEvent) {
        val payload = buildJsonObject {
            put("bookingId", "${event.bookingId}")
            put("branchId", "${tx.branchId}")
            put("event", event.name)
            put("version", event.version)
        }.toString()
        if (event.mail) tx.insertOutbox(event.bookingId, event.name, event.version, payload)
        tx.insertAudit(event.bookingId, event.who, event.name)
        // NOTIFY has no DSL form; pg_notify takes the channel and payload as parameters.
        val text = TextColumnType()
        TransactionManager.current().exec(
            "SELECT pg_notify(?, ?)",
            listOf(text to "branch_${tx.branchId}", text to payload),
        )
    }
}
