package booking

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

private const val STEP_MINUTES = 30L
private val STEP: Duration = Duration.ofMinutes(STEP_MINUTES)

/** A shift is working time; leave is time off inside it. */
enum class ShiftKind { SHIFT, LEAVE }

/** A half-open time range: start included, end excluded. */
data class Span(val start: Instant, val end: Instant) {
    init {
        require(start < end) { "empty span $start..$end" }
    }

    fun overlaps(o: Span) = start < o.end && o.start < end

    fun contains(o: Span) = start <= o.start && o.end <= end

    fun length(): Duration = Duration.between(start, end)
}

/** Opening hours in branch-local time. */
data class Hours(val open: LocalTime, val close: LocalTime) {
    init {
        require(close > open) { "close must be after open" }
    }
}

/** One advisor's working spans, leave and bookings for the day. */
data class AdvisorDay(val id: UUID, val shifts: List<Span>, val leave: List<Span>, val booked: List<Span>)

/** The bank's lead time and booking window. */
data class Rules(val windowDays: Int, val minLead: Duration)

/** Everything free-time needs for one branch, skill and local day. */
data class DayData(
    val zone: ZoneId,
    val day: LocalDate,
    val rules: Rules,
    val hours: Hours?,
    val closures: List<Span>,
    val advisors: List<AdvisorDay>,
)

/** The opening hours as instants. DST is handled by the zone rules. */
fun DayData.openSpan(): Span? = hours?.let {
    Span(day.atTime(it.open).atZone(zone).toInstant(), day.atTime(it.close).atZone(zone).toInstant())
}

/** Advisors free for the whole slot, in id order. */
fun DayData.freeAdvisors(slot: Span): List<UUID> =
    if (closures.any { it.overlaps(slot) }) {
        emptyList()
    } else {
        advisors
            .filter { a -> a.shifts.any { it.contains(slot) } && a.leave.none { it.overlaps(slot) } }
            .filter { a -> a.booked.none { it.overlaps(slot) } }
            .map { it.id }
    }

/** The first reason the slot is not bookable by the branch's rules, or null. */
fun DayData.rejection(slot: Span, now: Instant): String? {
    val open = openSpan()
    return when {
        slot.start < now.plus(rules.minLead) -> "too_soon"
        slot.start >= now.plus(Duration.ofDays(rules.windowDays.toLong())) -> "too_far"
        open == null || !open.contains(slot) -> "outside_hours"
        Duration.between(open.start, slot.start).toMinutes() % STEP_MINUTES != 0L -> "not_on_grid"
        closures.any { it.overlaps(slot) } -> "closed"
        else -> null
    }
}

/** Start times on the 30-minute grid where the whole [duration] fits with some advisor. */
fun DayData.freeStarts(duration: Duration, now: Instant): List<Instant> {
    val open = openSpan() ?: return emptyList()
    return generateSequence(open.start) { it.plus(STEP) }
        .takeWhile { it.plus(duration) <= open.end }
        .filter { start ->
            val slot = Span(start, start.plus(duration))
            rejection(slot, now) == null && freeAdvisors(slot).isNotEmpty()
        }
        .toList()
}

/** The [n] times closest to [to], earliest first. */
fun List<Instant>.nearest(to: Instant, n: Int): List<Instant> =
    sortedBy { Duration.between(to, it).abs() }.take(n).sorted()

/** The day without bookings: the exclusion constraint, not a read, decides who is free. */
internal fun DayData.ignoringBookings() = copy(advisors = advisors.map { it.copy(booked = emptyList()) })

