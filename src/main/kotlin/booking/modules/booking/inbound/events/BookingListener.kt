package booking.modules.booking.inbound.events

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext
import java.sql.SQLException
import java.time.Duration
import java.time.Instant
import za.skadush.framework.models.ModulithException

// A mail row due later (a retry) sends no NOTIFY, so the worker also wakes on this period.
private val RETRY_WAKE: Duration = Duration.ofSeconds(30)
private val PRUNE_EVERY: Duration = Duration.ofHours(1)
private val LOG = System.getLogger("booking.outbox")

/**
 * Reacts to queued booking events: a wake-up is a NOTIFY on the outbox channel or the retry timer, wake-ups that
 * arrive while a batch is being sent collapse into one, and each wake-up sends every row that is due, then prunes
 * hourly. A cycle that fails on the database (SQL error or `database_unavailable`) is logged and the next wake-up
 * retries it.
 */
class BookingListener(
    private val runOnce: () -> Int,
    private val prune: () -> Int,
    private val outboxNotices: Flow<*>,
) {
    private var lastPrune = Instant.EPOCH

    /** Collects until the caller's coroutine is cancelled. */
    suspend fun run() {
        merge(outboxNotices.map { }, every(RETRY_WAKE)).conflate().collect {
            try {
                withContext(Dispatchers.IO) { drain() }
            } catch (e: SQLException) {
                LOG.log(System.Logger.Level.WARNING, "outbox cycle failed, retrying", e)
            } catch (e: ModulithException) {
                // Db.tx maps a missing primary to database_unavailable; the next wake-up retries.
                // Anything else is a bug.
                if (e.errorCode != "database_unavailable") throw e
                LOG.log(System.Logger.Level.WARNING, "outbox cycle failed, database unavailable, retrying", e)
            }
        }
    }

    private fun drain() {
        do {
            val claimed = runOnce()
        } while (claimed > 0)

        if (Duration.between(lastPrune, Instant.now()) > PRUNE_EVERY) {
            prune()
            lastPrune = Instant.now()
        }
    }

    private fun every(period: Duration): Flow<Unit> = flow {
        emit(Unit)
        while (true) {
            delay(period.toMillis())
            emit(Unit)
        }
    }
}
