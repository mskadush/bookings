package booking.modules.booking.domain

import booking.models.AdvisorId
import booking.modules.booking.domain.models.AdvisorDay
import booking.modules.booking.domain.models.DayData
import booking.modules.booking.domain.models.Span
import java.time.Duration
import java.time.Instant

private const val STEP_MINUTES = 30L
private val STEP: Duration = Duration.ofMinutes(STEP_MINUTES)

/** The opening hours as instants. DST is handled by the zone rules. */
fun DayData.openSpan(): Span? = hours?.let {
    Span(day.atTime(it.open).atZone(zone).toInstant(), day.atTime(it.close).atZone(zone).toInstant())
}

/** Advisors free for the whole slot, in id order. */
fun DayData.freeAdvisors(slot: Span): List<AdvisorId> =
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
internal fun DayData.ignoringBookings() = DayData(
    zone,
    day,
    rules,
    hours,
    closures,
    advisors.map { AdvisorDay(it.id, it.shifts, it.leave, emptyList()) },
)
