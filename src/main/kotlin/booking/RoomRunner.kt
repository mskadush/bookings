package booking

import java.lang.System.Logger.Level.INFO
import java.time.Clock
import java.time.Duration
import java.time.Instant

private const val DEFAULT_HOLD_SECONDS = 180L
private const val HEAD = 50
private val LOG = System.getLogger("booking.room")

private const val ROOM_BRANCHES =
    "SELECT id, waiting_room_mode FROM branch WHERE waiting_room_mode <> 'OFF' ORDER BY id"
private const val IN_WINDOW =
    "SELECT count(*) FROM waiting_room_window WHERE branch_id = ? AND period @> ?::timestamptz"

/** Hold length and the on/off numbers, from the environment. */
data class RoomConfig(val holdTtl: Duration, val thresholds: Thresholds) {
    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()) = RoomConfig(
            Duration.ofSeconds(env["HOLD_SECONDS"]?.toLong() ?: DEFAULT_HOLD_SECONDS),
            Thresholds.fromEnv(env),
        )
    }
}

/**
 * The background half of the waiting room, run by every outbox worker once a second.
 *
 * Per branch not set to OFF: decide on or off (mode ON, a scheduled window, or AUTO by [Thresholds]), then, while
 * on, give the first waiting customers a HELD booking. Two workers may tick at once: the hold goes through the same
 * constraints as a confirm, so neither can admit more customers than there are free times, and a customer who is
 * already admitted fails the one-per-day index and is dropped from the queue.
 */
class RoomRunner(
    private val db: Db,
    private val store: RoomStore,
    private val clock: Clock,
    private val cfg: RoomConfig,
) {
    /** One pass over every branch with a waiting room. */
    fun tick() {
        val rooms = db.read { c -> c.query(ROOM_BRANCHES) { it.getLong(1) to it.getString(2) } }
        rooms.forEach { (branch, mode) -> if (decide(branch, mode, clock.instant())) admit(branch) }
    }

    private fun decide(branch: Long, mode: String, now: Instant): Boolean {
        val was = store.active(branch)
        val auto = mode == "AUTO" && cfg.thresholds.next(was, pressure(branch))
        val on = mode == "ON" || scheduled(branch, now) || auto
        store.setActive(branch, on)
        if (on != was) LOG.log(INFO, "waiting room of branch $branch is now ${if (on) "on" else "off"}")
        return on
    }

    private fun scheduled(branch: Long, now: Instant) =
        db.read { c -> c.query(IN_WINDOW, branch, now) { it.getLong(1) }.single() } > 0

    private fun pressure(branch: Long): Pressure {
        val seen = store.window(branch)
        return Pressure(seen.views, seen.attempts, seen.conflicts, db.freeSlots(clock, branch), store.queued(branch))
    }

    private fun admit(branch: Long) {
        store.head(branch, HEAD).forEach { (subject, want) ->
            try {
                val hold = db.hold(clock, cfg.holdTtl, branch, subject, want)
                if (hold != null) {
                    store.admit(branch, subject, hold, cfg.holdTtl)
                    store.leave(branch, subject)
                }
            } catch (e: ApiError) {
                // A customer who cannot be served (booked that day, unknown type) leaves the queue, not the loop.
                LOG.log(INFO, "customer dropped from the queue of branch $branch: ${e.code}")
                store.leave(branch, subject)
            }
        }
    }
}
