package booking

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import redis.clients.jedis.Jedis
import redis.clients.jedis.args.ExpiryOption
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

internal const val FREE_PREFIX = "free:"
private const val TTL_SECONDS = 60L
private val LOG = System.getLogger("booking.redis.cache")

/** Drops the shared entries of [days] (every skill), or the whole branch hash when [days] is null. */
internal fun evictShared(j: Jedis, branchId: Long, days: Set<LocalDate>?) {
    val key = "$FREE_PREFIX$branchId"
    if (days == null) {
        j.del(key)
        return
    }
    val suffixes = days.map { ":$it" }
    val fields = j.hkeys(key).filter { f -> suffixes.any { f.endsWith(it) } }
    if (fields.isNotEmpty()) j.hdel(key, *fields.toTypedArray())
}

/** The second level behind [FreeTimesCache]: shared by every Ktor of the region. */
interface SharedDays {
    /** The cached day, or null when absent, unreadable or the store is down. */
    fun get(branchId: Long, skillId: Long, day: LocalDate): DayData?

    /** Caches [data]; a store failure is swallowed, since the value can always be reloaded. */
    fun put(branchId: Long, skillId: Long, data: DayData)
}

/**
 * Redis as the second level: one hash per branch (`free:{branch}`), one field per (skill, day).
 *
 * A commit drops the days it changed ([RedisCommit]: their fields, or the whole hash for a schedule write), and the
 * hash expires 60 seconds after its first fill as the backstop for a lost eviction.
 */
class RedisSharedDays(private val redis: Redis) : SharedDays {
    override fun get(branchId: Long, skillId: Long, day: LocalDate): DayData? =
        redis.safely(null) { it.hget("$FREE_PREFIX$branchId", "$skillId:$day") }?.let {
            try {
                Json.decodeFromString<DayDto>(it).toDay()
            } catch (e: SerializationException) {
                LOG.log(System.Logger.Level.WARNING, "bad cache entry", e)
                null
            }
        }

    override fun put(branchId: Long, skillId: Long, data: DayData) {
        redis.safely(Unit) { j ->
            val key = "$FREE_PREFIX$branchId"
            j.hset(key, "$skillId:${data.day}", Json.encodeToString(DayDto.of(data)))
            j.expire(key, TTL_SECONDS, ExpiryOption.NX)
        }
    }
}

// The wire shape of a DayData: instants and times as ISO text.
@Serializable
private class SpanDto(val from: String, val to: String) {
    fun toSpan() = Span(Instant.parse(from), Instant.parse(to))

    companion object {
        fun of(s: Span) = SpanDto("${s.start}", "${s.end}")
    }
}

private fun spans(list: List<Span>) = list.map { SpanDto.of(it) }

@Serializable
private class AdvisorDto(val id: Long, val shifts: List<SpanDto>, val leave: List<SpanDto>, val booked: List<SpanDto>)

@Serializable
private class DayDto(
    val zone: String,
    val day: String,
    val windowDays: Int,
    val leadSeconds: Long,
    val open: String?,
    val close: String?,
    val closures: List<SpanDto>,
    val advisors: List<AdvisorDto>,
) {
    fun toDay() = DayData(
        ZoneId.of(zone), LocalDate.parse(day), Rules(windowDays, Duration.ofSeconds(leadSeconds)),
        if (open != null && close != null) Hours(LocalTime.parse(open), LocalTime.parse(close)) else null,
        closures.map { it.toSpan() },
        advisors.map { a ->
            AdvisorDay(a.id, a.shifts.map { it.toSpan() }, a.leave.map { it.toSpan() }, a.booked.map { it.toSpan() })
        },
    )

    companion object {
        fun of(d: DayData) = DayDto(
            d.zone.id, "${d.day}", d.rules.windowDays, d.rules.minLead.seconds,
            d.hours?.open?.toString(), d.hours?.close?.toString(),
            spans(d.closures),
            d.advisors.map { a ->
                AdvisorDto(a.id, spans(a.shifts), spans(a.leave), spans(a.booked))
            },
        )
    }
}
