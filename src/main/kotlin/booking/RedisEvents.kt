package booking

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import redis.clients.jedis.JedisPubSub
import redis.clients.jedis.exceptions.JedisException
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

private const val RETRY_MILLIS = 1000L
private const val BUFFER = 64
private const val RESYNC = """{"event":"RESYNC"}"""
private const val PREFIX = "branch:"
private val LOG = System.getLogger("booking.events")

/** Where the staff SSE streams get their events: Postgres NOTIFY (Tier 1) or Redis pub/sub (Tier 3). */
interface EventSource : AutoCloseable {
    /** The payloads of one branch, and a RESYNC event whenever the source reconnects. */
    fun events(branchId: Long): Flow<String>
}

/**
 * After a branch transaction commits: drop the changed days of the branch's cached free times (all, for a schedule
 * write), then publish its events.
 *
 * Evicting after the commit, never before, keeps a reader from refilling the cache with pre-commit data.
 * A Redis failure is logged: events are not durable and the cache has a TTL.
 */
class RedisCommit(private val redis: Redis) : AfterCommit {
    /** The hook for [Db.afterCommit]: the changed [days] only, or the whole branch when null. */
    override fun invoke(branchId: Long, payloads: List<String>, days: Set<LocalDate>?) = redis.safely(Unit) { j ->
        evictShared(j, branchId, days)
        payloads.forEach { j.publish("$PREFIX$branchId", it) }
    }
}

/**
 * The one pattern subscription of this process, fanned out to the SSE streams of each branch.
 *
 * Redis lets many Ktor instances share events without each holding a listening database connection. The
 * subscription reopens after any failure and every (re)subscribe sends RESYNC, as the Postgres source does.
 *
 * It is also the eviction channel of the cache's first level: [onChange] gets the branch of every message, which
 * [RedisCommit] publishes only after it deleted the shared entry; null after a (re)subscribe, when messages may
 * have been lost.
 */
class RedisBranchEvents(
    private val redis: Redis,
    private val onChange: (branchId: Long?, payload: String) -> Unit = { _, _ -> },
) : EventSource {
    private val flows = ConcurrentHashMap<Long, MutableSharedFlow<String>>()

    @Volatile private var running = true

    @Volatile private var current: JedisPubSub? = null

    init {
        thread(isDaemon = true, name = "redis-events") { keepSubscribed() }
    }

    override fun events(branchId: Long): Flow<String> = flow(branchId).asSharedFlow()

    override fun close() {
        running = false
        current?.punsubscribe()
    }

    private fun flow(branchId: Long) = flows.computeIfAbsent(branchId) {
        MutableSharedFlow(extraBufferCapacity = BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    }

    private fun keepSubscribed() {
        while (running) {
            try {
                val listener = Listener()
                current = listener
                redis.use { it.psubscribe(listener, "$PREFIX*") }
            } catch (e: JedisException) {
                LOG.log(System.Logger.Level.WARNING, "redis subscription lost, reconnecting", e)
            }
            if (running) Thread.sleep(RETRY_MILLIS)
        }
    }

    private inner class Listener : JedisPubSub() {
        override fun onPSubscribe(pattern: String?, subscribedChannels: Int) {
            onChange(null, RESYNC)
            flows.values.forEach { it.tryEmit(RESYNC) }
        }

        override fun onPMessage(pattern: String?, channel: String?, message: String?) {
            val id = channel?.removePrefix(PREFIX)?.toLongOrNull()
            if (id == null || message == null) return
            onChange(id, message)
            flow(id).tryEmit(message)
        }
    }
}
