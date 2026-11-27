package booking

import redis.clients.jedis.Jedis
import redis.clients.jedis.JedisPool
import redis.clients.jedis.JedisSentinelPool
import redis.clients.jedis.exceptions.JedisException
import java.net.URI

private val LOG = System.getLogger("booking.redis")

/** The regional Redis: a sentinel set and the master's name (Compose), or one node by URL (tests). */
data class RedisConfig(val sentinels: Set<String>, val master: String, val url: String?) {
    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()) = RedisConfig(
            sentinels = env["REDIS_SENTINELS"].orEmpty().split(',').filter { it.isNotBlank() }.toSet(),
            master = env["REDIS_MASTER"] ?: "booking",
            url = env["REDIS_URL"],
        )
    }
}

/** A pool that hands out one Jedis connection per call. */
class Redis(private val borrow: () -> Jedis, private val release: () -> Unit) : AutoCloseable {
    /** Runs [block] on a borrowed connection. A Redis failure propagates. */
    fun <T> use(block: (Jedis) -> T): T = borrow().use(block)

    /** Runs [block]; a Redis failure is logged and [default] returned. Redis holds only copies, so this is safe. */
    fun <T> safely(default: T, block: (Jedis) -> T): T = try {
        use(block)
    } catch (e: JedisException) {
        LOG.log(System.Logger.Level.WARNING, "redis call failed", e)
        default
    }

    override fun close() = release()
}

/** Connects through Sentinel when configured, so a promoted replica is found without a restart. */
fun redisOf(cfg: RedisConfig): Redis =
    if (cfg.sentinels.isNotEmpty()) {
        val pool = JedisSentinelPool(cfg.master, cfg.sentinels)
        Redis({ pool.resource }, pool::close)
    } else {
        val pool = JedisPool(URI(requireNotNull(cfg.url) { "set REDIS_SENTINELS or REDIS_URL" }))
        Redis({ pool.resource }, pool::close)
    }
