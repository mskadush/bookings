package booking.modules.booking.outbound.persistence

import booking.models.BookingId
import booking.modules.booking.domain.models.PendingMail
import booking.modules.booking.outbound.persistence.models.Bookings
import booking.modules.booking.outbound.persistence.models.Customers
import booking.modules.booking.outbound.persistence.models.Outbox
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Instant
import java.util.UUID

/** Queues one mail for the outbox worker, in the change's own transaction. */
fun BranchTx.insertOutbox(bookingId: BookingId, name: String, version: Int, payload: String) {
    Outbox.insert {
        it[Outbox.bookingId] = bookingId.value
        it[event] = name
        it[Outbox.version] = version
        it[Outbox.payload] = payload
    }
}

/** Claims up to [limit] due rows with FOR UPDATE SKIP LOCKED, so two workers never take the same row. */
fun ReadTx.claimDue(now: Instant, limit: Int): List<PendingMail> =
    Outbox.join(Bookings, JoinType.INNER, Outbox.bookingId, Bookings.id)
        .join(Customers, JoinType.INNER, Bookings.customerId, Customers.id)
        .select(Outbox.id, Outbox.bookingId, Outbox.event, Bookings.period, Customers.email, Outbox.attempts)
        .where { Outbox.sentAt.isNull() and (Outbox.nextAttemptAt lessEq now) }
        .orderBy(Outbox.id)
        .limit(limit)
        .forUpdate(ForUpdateOption.PostgreSQL.ForUpdate(ForUpdateOption.PostgreSQL.MODE.SKIP_LOCKED, Outbox))
        .map {
            PendingMail(
                it[Outbox.id], it[Outbox.bookingId], it[Outbox.event], it[Bookings.period].start,
                it[Customers.email], it[Outbox.attempts],
            )
        }

/** Marks a row sent. */
fun ReadTx.markSent(id: UUID, at: Instant) {
    Outbox.update({ Outbox.id eq id }) { it[sentAt] = at }
}

/** Records a failed try and when the next one is due. */
fun ReadTx.markFailed(mail: PendingMail, next: Instant) {
    Outbox.update({ Outbox.id eq mail.id }) {
        it[attempts] = mail.attempts + 1
        it[nextAttemptAt] = next
    }
}

/** Deletes rows sent before [cutoff]; returns how many. */
fun ReadTx.pruneSentBefore(cutoff: Instant): Int = Outbox.deleteWhere { sentAt less cutoff }
