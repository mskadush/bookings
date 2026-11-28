package booking.modules.booking.domain

import booking.modules.booking.domain.models.DayData
import booking.modules.booking.domain.models.Span
import io.ktor.http.HttpStatusCode
import za.skadush.framework.models.ModulithException
import java.time.Duration
import java.time.Instant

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
