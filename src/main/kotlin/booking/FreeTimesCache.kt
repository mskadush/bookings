package booking

import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Ticker
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.metrics.Meter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.LongAdder

private val TTL: Duration = Duration.ofMinutes(1)
private const val MAX_BRANCHES = 1_000L
private val RESULT = AttributeKey.stringKey("result")

private data class DayKey(val skillId: Long, val day: LocalDate)

/**
 * The inputs of free-time (a [DayData]) per (branch, skill, day), in this process only.
 *
 * Entries are grouped by branch so a schedule write drops the whole branch, a booking change only its days, and they
 * die together one [TTL] after the branch's first entry (a backstop for a missed NOTIFY). A stale entry is safe: the
 * confirm transaction re-checks.
 *
 * With a [shared] second level (Tier 3: a regional Redis), a local miss asks it before the database, and a database
 * load fills it. A [shared] failure is the store's own business: it answers null and drops writes.
 */
class FreeTimesCache(
    ticker: Ticker = Ticker.systemTicker(),
    ttl: Duration = TTL,
    private val shared: SharedDays? = null,
) {
    private val branches = Caffeine.newBuilder().ticker(ticker).expireAfterWrite(ttl).maximumSize(MAX_BRANCHES)
        .build<Long, ConcurrentHashMap<DayKey, DayData>>()
    private val hits = LongAdder()
    private val misses = LongAdder()

    /** The cached day, or [load]'s result, which is then cached. */
    fun day(branchId: Long, skillId: Long, day: LocalDate, load: () -> DayData): DayData {
        val entries = branches.get(branchId) { ConcurrentHashMap() }
        val key = DayKey(skillId, day)
        val local = entries[key]
        val remote = if (local == null) shared?.get(branchId, skillId, day) else null
        (if (local != null || remote != null) hits else misses).increment()
        return local ?: (remote ?: load().also { shared?.put(branchId, skillId, it) }).also { entries[key] = it }
    }

    /**
     * Drops the branch's entries of the given local [days] (all skills: a booking takes an advisor who has several),
     * or the whole branch when [days] is null. Call after the change has committed, never before.
     */
    fun evict(branchId: Long, days: Set<LocalDate>? = null) {
        if (days == null) {
            branches.invalidate(branchId)
        } else {
            branches.getIfPresent(branchId)?.keys?.removeIf { it.day in days }
        }
    }

    /** Evicts for a NOTIFY [payload]: the days it names, or the whole branch when it names none (or is unreadable). */
    fun evictFor(branchId: Long, payload: String) {
        val days = runCatching {
            Json.parseToJsonElement(payload).jsonObject["days"]?.jsonArray
                ?.map { LocalDate.parse(it.jsonPrimitive.content) }
        }.getOrNull()
        evict(branchId, days?.toSet())
    }

    /** Drops everything, for when NOTIFY events may have been missed. */
    fun clear() = branches.invalidateAll()

    /** Hits over lookups since start, or 0 before the first lookup. */
    fun hitRate(): Double {
        val hit = hits.sum()
        val total = hit + misses.sum()
        return if (total == 0L) 0.0 else hit.toDouble() / total
    }

    /** Exports `booking.cache.requests{result=hit|miss}`; Prometheus: `booking_cache_requests_total`. */
    fun observe(meter: Meter) {
        meter.counterBuilder("booking.cache.requests").setDescription("Free-times cache lookups").buildWithCallback {
            it.record(hits.sum(), Attributes.of(RESULT, "hit"))
            it.record(misses.sum(), Attributes.of(RESULT, "miss"))
        }
    }
}
