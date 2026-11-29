package booking.modules.booking.domain

import booking.modules.booking.outbound.mail.SendGridClient
import booking.modules.booking.outbound.persistence.claimDue
import booking.modules.booking.outbound.persistence.inTx
import booking.modules.booking.outbound.persistence.markFailed
import booking.modules.booking.outbound.persistence.markSent
import booking.modules.booking.outbound.persistence.pruneSentBefore
import booking.platform.infrastructure.persistence.Db
import java.time.Duration
import java.time.Instant
import kotlin.math.min

private const val BATCH = 50
private const val MAX_BACKOFF_SECONDS = 600L
private const val PRUNE_DAYS = 30L
private val LOG = System.getLogger("booking.outbox")

/**
 * Sends outbox rows through SendGrid, at least once.
 *
 * A batch is claimed with FOR UPDATE SKIP LOCKED and held until every send has been tried, so two workers never take
 * the same row and a crashed worker's rows return to the pool. A row is marked sent only after a 2xx answer.
 * SendGrid has no idempotency key, so a crash between send and commit can send a row twice.
 */
class MailDeliveryService(private val db: Db, private val mail: SendGridClient) {
    /** Claims one batch and tries each row. Returns how many rows it claimed. */
    fun runOnce(): Int = db.inTx {
        val rows = claimDue(Instant.now(), BATCH)
        for (row in rows) {
            if (mail.send(row)) {
                markSent(row.id, Instant.now())
                LOG.log(System.Logger.Level.INFO, "sent ${row.event} mail booking=${row.bookingId} outbox=${row.id}")
            } else {
                markFailed(row, Instant.now().plusSeconds(backoffSeconds(row.attempts)))
            }
        }
        rows.size
    }

    /** Deletes rows sent more than 30 days ago. */
    fun prune(): Int = db.inTx { pruneSentBefore(Instant.now().minus(Duration.ofDays(PRUNE_DAYS))) }

    // 1, 2, 4 ... seconds, capped.
    private fun backoffSeconds(attempts: Int) = min(1L shl min(attempts, Long.SIZE_BITS - 2), MAX_BACKOFF_SECONDS)
}
