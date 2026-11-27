package booking.modules.booking.outbound.events

import booking.models.BookingId
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.models.Audit
import booking.modules.booking.outbound.persistence.models.Outbox
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager

/** Mail (when [mail]), audit and NOTIFY for one change, in the change's own transaction. */
internal fun BranchTx.record(bookingId: BookingId, what: String, version: Int, who: String, mail: Boolean = true) {
    val payload = buildJsonObject {
        put("bookingId", "$bookingId")
        put("branchId", "$branchId")
        put("event", what)
        put("version", version)
    }.toString()
    if (mail) {
        Outbox.insert {
            it[Outbox.bookingId] = bookingId.value
            it[event] = what
            it[Outbox.version] = version
            it[Outbox.payload] = payload
        }
    }
    Audit.insert {
        it[Audit.bookingId] = bookingId.value
        it[Audit.who] = who
        it[Audit.what] = what
    }
    // NOTIFY has no DSL form; pg_notify takes the channel and payload as parameters.
    val text = TextColumnType()
    TransactionManager.current().exec("SELECT pg_notify(?, ?)", listOf(text to "branch_$branchId", text to payload))
}
