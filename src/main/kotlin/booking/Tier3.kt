package booking

import redis.clients.jedis.exceptions.JedisException
import java.time.Clock
import java.time.Instant

private const val DEFAULT_DIRECTORY = "/etc/booking/directory.json"
private val JOBS_LOG = System.getLogger("booking.tier3")

/** Everything Tier 3 adds to the API, in one piece so that [module] takes a single optional argument. */
class Tier3(
    val events: EventSource,
    val cache: FreeTimesCache,
    val room: WaitingRoom,
    val tenants: TenantGuard,
) {
    companion object {
        /** Redis cache, Redis pub/sub for SSE, the waiting room and the tenant guard of this region. */
        fun fromEnv(redis: Redis, clock: Clock, env: Map<String, String> = System.getenv()): Tier3 {
            val region = env["REGION"] ?: error("missing env REGION")
            val directory = Directory.fromFile(env["DIRECTORY_FILE"] ?: DEFAULT_DIRECTORY)
            val room = WaitingRoom(RedisRoomStore(redis, clock))
            return Tier3(
                RedisBranchEvents(redis),
                CountingCache(RedisFreeTimesCache(redis), room),
                room,
                TenantGuard(region, directory),
            )
        }
    }
}

/** What the outbox service runs besides mail: the hold sweeper and the waiting-room controller. */
class Tier3Jobs(private val db: Db, private val runner: RoomRunner, private val clock: Clock) {
    /** One pass. A Redis outage skips the room for this pass; the sweeper needs only Postgres. */
    fun tick(now: Instant = clock.instant()): Int {
        try {
            runner.tick()
        } catch (e: JedisException) {
            JOBS_LOG.log(System.Logger.Level.WARNING, "waiting room skipped, redis unavailable", e)
        }
        return db.sweepExpiredHolds(now)
    }

    companion object {
        fun fromEnv(db: Db, redis: Redis, clock: Clock, env: Map<String, String> = System.getenv()) =
            Tier3Jobs(db, RoomRunner(db, RedisRoomStore(redis, clock), clock, RoomConfig.fromEnv(env)), clock)
    }
}
