package booking.modules.booking.domain

import booking.models.AdvisorId
import booking.modules.booking.domain.models.AdvisorDay
import booking.modules.booking.domain.models.DayData
import booking.modules.booking.domain.models.Span
import booking.platform.infrastructure.ktor.BODY_PREFIX
import booking.platform.infrastructure.ktor.jsonStrings
import io.ktor.http.HttpStatusCode
import za.skadush.framework.models.ModulithException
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

private fun DayData.tooSoon(slot: Span, now: Instant) = slot.start < now.plus(rules.minLead)

private fun DayData.tooFar(slot: Span, now: Instant) =
    slot.start >= now.plus(Duration.ofDays(rules.windowDays.toLong()))

private fun DayData.outsideHours(slot: Span) = openSpan().let { it == null || !it.contains(slot) }

private fun DayData.offGrid(slot: Span) =
    openSpan()?.let { Duration.between(it.start, slot.start).toMinutes() % STEP_MINUTES != 0L } ?: false

private fun DayData.closed(slot: Span) = closures.any { it.overlaps(slot) }

/** True when the branch's rules allow the slot: lead time, window, hours, grid and closures. */
fun DayData.isBookable(slot: Span, now: Instant) =
    !tooSoon(slot, now) && !tooFar(slot, now) && !outsideHours(slot) && !offGrid(slot) && !closed(slot)

/** Throws the 409 for the first rule the slot breaks, or returns when the slot is bookable. */
fun DayData.requireBookable(slot: Span, now: Instant) {
    val refusal = when {
        tooSoon(slot, now) -> ModulithException(
            statusCode = HttpStatusCode.Conflict,
            errorCode = "too_soon",
            displayMessage = "That time is too soon to book.",
            message = "Slot starts before the branch minimum lead time",
        )
        tooFar(slot, now) -> ModulithException(
            statusCode = HttpStatusCode.Conflict,
            errorCode = "too_far",
            displayMessage = "That time is too far ahead to book.",
            message = "Slot starts after the branch booking window",
        )
        outsideHours(slot) -> ModulithException(
            statusCode = HttpStatusCode.Conflict,
            errorCode = "outside_hours",
            displayMessage = "That time is outside opening hours.",
            message = "Slot is not inside the opening hours of the day",
        )
        offGrid(slot) -> ModulithException(
            statusCode = HttpStatusCode.Conflict,
            errorCode = "not_on_grid",
            displayMessage = "Pick a time on the half hour.",
            message = "Slot start is not on the 30 minute grid from opening",
        )
        closed(slot) -> ModulithException(
            statusCode = HttpStatusCode.Conflict,
            errorCode = "closed",
            displayMessage = "The branch is closed at that time.",
            message = "Slot overlaps a branch closure",
        )
        else -> null
    }
    if (refusal != null) throw refusal
}

/** The `nearby` times as public response metadata; nothing when there are none. */
fun nearbyMetadata(times: List<Instant>): Map<String, String> =
    if (times.isEmpty()) emptyMap() else mapOf(BODY_PREFIX + "nearby" to jsonStrings(times.map { "$it" }))

/** Start times on the 30-minute grid where the whole [duration] fits with some advisor. */
fun DayData.freeStarts(duration: Duration, now: Instant): List<Instant> {
    val open = openSpan() ?: return emptyList()
    return generateSequence(open.start) { it.plus(STEP) }
        .takeWhile { it.plus(duration) <= open.end }
        .filter { start ->
            val slot = Span(start, start.plus(duration))
            isBookable(slot, now) && freeAdvisors(slot).isNotEmpty()
        }
        .toList()
}

/** The [n] times closest to [to], earliest first. */
fun List<Instant>.nearest(to: Instant, n: Int): List<Instant> =
    sortedBy { Duration.between(to, it).abs() }.take(n).sorted()

/** The day without bookings: the exclusion constraint, not a read, decides who is free. */
fun DayData.ignoringBookings() = DayData(
    zone,
    day,
    rules,
    hours,
    closures,
    advisors.map { AdvisorDay(it.id, it.shifts, it.leave, emptyList()) },
)
