package booking.modules.booking.outbound.events

import booking.modules.booking.domain.models.BookingEvent
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.insertAudit
import booking.modules.booking.outbound.persistence.insertOutbox
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager

/** The channel the outbox worker listens on: a row is waiting. */
const val OUTBOX_CHANNEL = "outbox"

/**
 * Mail (when the event asks for it), audit and NOTIFY for one change, in the change's own transaction. A mail row
 * also notifies [OUTBOX_CHANNEL], so the worker wakes at commit instead of polling.
 */
class BookingEventPublisher {
    fun publish(tx: BranchTx, event: BookingEvent) {
        val payload = buildJsonObject {
            put("bookingId", "${event.bookingId}")
            put("branchId", "${tx.branchId}")
            put("event", event.name)
            put("version", event.version)
        }.toString()
        tx.insertAudit(event.bookingId, event.who, event.name)
        // NOTIFY has no DSL form; pg_notify takes the channel and payload as parameters. Both go out on commit.
        if (event.mail) {
            tx.insertOutbox(event.bookingId, event.name, event.version, payload)
            notify(OUTBOX_CHANNEL, payload)
        }
        notify("branch_${tx.branchId}", payload)
    }

    private fun notify(channel: String, payload: String) {
        val text = TextColumnType()
        TransactionManager.current().exec("SELECT pg_notify(?, ?)", listOf(text to channel, text to payload))
    }
}
