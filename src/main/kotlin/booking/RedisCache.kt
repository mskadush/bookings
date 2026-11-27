package booking

import kotlinx.serialization.json.Json
import redis.clients.jedis.args.ExpiryOption
import java.time.LocalDate

internal const val FREE_PREFIX = "free:"
private const val TTL_SECONDS = 60L

/** The picker's free-time answers, cached per branch, type and day. A stale answer is safe: confirm re-checks. */
interface FreeTimesCache {
    /** The cached answer, or [load] and cache it. */
    suspend fun get(
        branchId: Long,
        typeId: Long,
        day: LocalDate,
        load: suspend () -> FreeTimesResponse,
    ): FreeTimesResponse

    companion object {
        /** No cache: every call loads. Tier 1 behaviour. */
        val NONE = object : FreeTimesCache {
            override suspend fun get(
                branchId: Long,
                typeId: Long,
                day: LocalDate,
                load: suspend () -> FreeTimesResponse,
            ) = load()
        }
    }
}

/**
 * Redis as the cache: one hash per branch, one field per (type, day).
 *
 * A branch's answers die together: [RedisCommit] deletes the hash after a commit, and the hash expires 60 seconds
 * after its first fill as the backstop for a lost eviction. A Redis failure only costs a database read.
 */
class RedisFreeTimesCache(private val redis: Redis) : FreeTimesCache {
    override suspend fun get(
        branchId: Long,
        typeId: Long,
        day: LocalDate,
        load: suspend () -> FreeTimesResponse,
    ): FreeTimesResponse {
        val key = "$FREE_PREFIX$branchId"
        val field = "$typeId:$day"
        val hit = blocking { redis.safely(null) { it.hget(key, field) } }
        if (hit != null) return Json.decodeFromString(FreeTimesResponse.serializer(), hit)
        val fresh = load()
        blocking {
            redis.safely(Unit) { j ->
                j.hset(key, field, Json.encodeToString(FreeTimesResponse.serializer(), fresh))
                j.expire(key, TTL_SECONDS, ExpiryOption.NX)
            }
        }
        return fresh
    }
}
