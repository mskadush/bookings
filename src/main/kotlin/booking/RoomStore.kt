package booking

import kotlinx.serialization.json.Json
import redis.clients.jedis.params.ZAddParams
import java.time.Clock
import java.time.Duration
import java.time.LocalDate

private const val ACTIVE_SECONDS = 30L
private const val QUEUE_SECONDS = 1800L
private const val BUCKET_SECONDS = 10L
private const val BUCKETS = 3
private const val COUNTER_SECONDS = 60L

/** What the picker and confirm routes report about a branch. */
enum class Hit { VIEW, ATTEMPT, CONFLICT }

/** Counts of each [Hit] over the recent window. */
data class Counts(val views: Long, val attempts: Long, val conflicts: Long)

/** The waiting room's state: is it on, who waits, who was admitted, what the branch saw. Redis in production. */
interface RoomStore : RoomCounters {
    fun active(branchId: Long): Boolean

    /** Marks the room on for a short while (the controller renews it), or off. */
    fun setActive(branchId: Long, on: Boolean)

    /** Queues the customer once; asking again keeps the place. */
    fun join(branchId: Long, subject: String, want: Want)

    /** One-based place in the queue, or null if not queued. */
    fun position(branchId: Long, subject: String): Long?

    fun queued(branchId: Long): Long

    /** The first [limit] waiting customers, in order. */
    fun head(branchId: Long, limit: Int): List<Pair<String, Want>>

    fun leave(branchId: Long, subject: String)

    /** Stores the admission token for as long as the hold lasts. */
    fun admit(branchId: Long, subject: String, token: Admission, ttl: Duration)

    fun admitted(branchId: Long, subject: String): Admission?
}

/** What the picker and confirm routes saw of a branch, in 10-second buckets. */
interface RoomCounters {
    fun hit(branchId: Long, kind: Hit)

    fun window(branchId: Long): Counts
}

private fun Want.encode() = "$typeId|$day"

private fun String.toWant() = substringBefore('|').toLong().let { Want(it, LocalDate.parse(substringAfter('|'))) }

private fun key(branchId: Long, name: String) = "wr:$branchId:$name"

private fun counter(branchId: Long, kind: Hit, bucket: Long) = key(branchId, "c:$kind:$bucket")

private fun Clock.bucket() = instant().epochSecond / BUCKET_SECONDS

/**
 * [RoomStore] on the regional Redis. Keys per branch: `on` (with a TTL, so a dead controller turns the room off),
 * `q` (sorted set, score from a counter), `want` (hash), `adm:<subject>` (TTL = hold), and 10-second counters.
 * Queue keys expire after 30 minutes without a join: the queue is minutes of data, lost data means "join again".
 */
class RedisRoomStore(private val redis: Redis, clock: Clock = Clock.systemUTC()) :
    RoomStore,
    RoomCounters by RedisCounters(redis, clock) {
    override fun active(branchId: Long) = redis.safely(false) { it.exists(key(branchId, "on")) }

    override fun setActive(branchId: Long, on: Boolean) = redis.use { j ->
        if (on) j.setex(key(branchId, "on"), ACTIVE_SECONDS, "1") else j.del(key(branchId, "on"))
        Unit
    }

    override fun join(branchId: Long, subject: String, want: Want) = redis.use { j ->
        val q = key(branchId, "q")
        val w = key(branchId, "want")
        j.zadd(q, j.incr(key(branchId, "seq")).toDouble(), subject, ZAddParams.zAddParams().nx())
        j.hset(w, subject, want.encode())
        j.expire(q, QUEUE_SECONDS)
        j.expire(w, QUEUE_SECONDS)
        Unit
    }

    override fun queued(branchId: Long) = redis.safely(0L) { it.zcard(key(branchId, "q")) }

    override fun position(branchId: Long, subject: String) =
        redis.safely(null) { j -> j.zrank(key(branchId, "q"), subject)?.plus(1) }

    override fun head(branchId: Long, limit: Int): List<Pair<String, Want>> = redis.use { j ->
        val subjects = j.zrange(key(branchId, "q"), 0, (limit - 1).toLong())
        if (subjects.isEmpty()) return@use emptyList()
        val wants = j.hmget(key(branchId, "want"), *subjects.toTypedArray())
        subjects.zip(wants).mapNotNull { (s, w) -> w?.let { s to it.toWant() } }
    }

    override fun leave(branchId: Long, subject: String) = redis.use { j ->
        j.zrem(key(branchId, "q"), subject)
        j.hdel(key(branchId, "want"), subject)
        Unit
    }

    override fun admit(branchId: Long, subject: String, token: Admission, ttl: Duration) = redis.use { j ->
        j.setex(key(branchId, "adm:$subject"), ttl.seconds, Json.encodeToString(Admission.serializer(), token))
        Unit
    }

    override fun admitted(branchId: Long, subject: String) = redis.safely(null) { j ->
        j.get(key(branchId, "adm:$subject"))?.let { Json.decodeFromString(Admission.serializer(), it) }
    }
}

/** [RoomCounters] on Redis: one counter per kind and bucket, expiring on its own. */
class RedisCounters(private val redis: Redis, private val clock: Clock) : RoomCounters {
    override fun hit(branchId: Long, kind: Hit) {
        redis.safely(Unit) { j ->
            val counter = counter(branchId, kind, clock.bucket())
            if (j.incr(counter) == 1L) j.expire(counter, COUNTER_SECONDS)
        }
    }

    override fun window(branchId: Long): Counts = redis.use { j ->
        val now = clock.bucket()
        fun sum(kind: Hit): Long {
            val keys = (0 until BUCKETS).map { counter(branchId, kind, now - it) }
            return j.mget(*keys.toTypedArray()).sumOf { it?.toLong() ?: 0L }
        }
        Counts(sum(Hit.VIEW), sum(Hit.ATTEMPT), sum(Hit.CONFLICT))
    }
}
