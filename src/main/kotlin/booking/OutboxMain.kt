package booking

import booking.modules.booking.domain.MailConfig
import booking.modules.booking.domain.OutboxWorker
import booking.platform.infrastructure.config.AppConfig
import booking.platform.infrastructure.persistence.connect
import java.sql.SQLException
import java.time.Duration
import java.time.Instant

private const val POLL_MILLIS = 1000L
private val PRUNE_EVERY: Duration = Duration.ofHours(1)
private val LOG = System.getLogger("booking.outbox")

/** Outbox worker entry point: send, sleep when idle, prune hourly. Survives a DB failover by retrying. */
fun main() {
    val cfg = AppConfig.load()
    val worker = OutboxWorker(connect(cfg.db), MailConfig(cfg.sendgrid.url, cfg.sendgrid.apiKey, cfg.mail.from))
    var lastPrune = Instant.EPOCH
    while (true) {
        var claimed = 0
        try {
            claimed = worker.runOnce()
            if (Duration.between(lastPrune, Instant.now()) > PRUNE_EVERY) {
                worker.prune()
                lastPrune = Instant.now()
            }
        } catch (e: SQLException) {
            LOG.log(System.Logger.Level.WARNING, "outbox cycle failed, retrying", e)
        }
        if (claimed == 0) Thread.sleep(POLL_MILLIS)
    }
}
