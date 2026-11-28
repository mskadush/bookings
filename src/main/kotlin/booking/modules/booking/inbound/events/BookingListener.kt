package booking.modules.booking.inbound.events

import booking.modules.booking.domain.MailDeliveryService
import java.sql.SQLException
import java.time.Duration
import java.time.Instant

private const val POLL_MILLIS = 1000L
private val PRUNE_EVERY: Duration = Duration.ofHours(1)
private val LOG = System.getLogger("booking.outbox")

/** Reacts to queued booking events: sends mail, sleeps when idle, prunes hourly. Survives a DB failover by retrying. */
class BookingListener(private val delivery: MailDeliveryService) {
    /** Runs until the process stops. */
    fun run() {
        var lastPrune = Instant.EPOCH
        // TODO: MS - Why do we need while true/running/listening? seems like hacks that can be avoided by using channels
        while (true) {
            var claimed = 0
            try {
                claimed = delivery.runOnce()
                if (Duration.between(lastPrune, Instant.now()) > PRUNE_EVERY) {
                    delivery.prune()
                    lastPrune = Instant.now()
                }
            } catch (e: SQLException) {
                LOG.log(System.Logger.Level.WARNING, "outbox cycle failed, retrying", e)
            }
            if (claimed == 0) Thread.sleep(POLL_MILLIS)
        }
    }
}
