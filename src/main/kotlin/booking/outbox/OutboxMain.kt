package booking.outbox

import booking.DbConfig
import booking.RedisCommit
import booking.RedisConfig
import booking.Tier3Jobs
import booking.connect
import booking.redisOf
import redis.clients.jedis.exceptions.JedisException
import java.sql.SQLException
import java.time.Clock
import java.time.Duration
import java.time.Instant

private const val POLL_MILLIS = 1000L
private val PRUNE_EVERY: Duration = Duration.ofHours(1)
private val LOG = System.getLogger("booking.outbox")

/** Outbox worker entry point: send, sleep when idle, prune hourly. Survives a DB failover by retrying. */
fun main() {
    val env = System.getenv()
    val redis = redisOf(RedisConfig.fromEnv())
    val db = connect(DbConfig.fromEnv(), RedisCommit(redis))
    val jobs = Tier3Jobs.fromEnv(db, redis, Clock.systemUTC())
    val worker = OutboxWorker(
        db,
        MailConfig(
            env["SENDGRID_URL"] ?: "https://api.sendgrid.com",
            env["SENDGRID_API_KEY"] ?: error("missing env SENDGRID_API_KEY"),
            env["MAIL_FROM"] ?: "bookings@example.com",
        ),
    )
    var lastPrune = Instant.EPOCH
    while (true) {
        var claimed = 0
        try {
            claimed = worker.runOnce()
            jobs.tick()
            if (Duration.between(lastPrune, Instant.now()) > PRUNE_EVERY) {
                worker.prune()
                lastPrune = Instant.now()
            }
        } catch (e: SQLException) {
            LOG.log(System.Logger.Level.WARNING, "outbox cycle failed, retrying", e)
        } catch (e: JedisException) {
            LOG.log(System.Logger.Level.WARNING, "redis unavailable, retrying", e)
        }
        if (claimed == 0) Thread.sleep(POLL_MILLIS)
    }
}
