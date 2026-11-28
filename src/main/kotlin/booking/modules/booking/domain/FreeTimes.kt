package booking.modules.booking.domain

import booking.models.AdvisorId
import booking.modules.booking.domain.models.AdvisorDay
import booking.modules.booking.domain.models.Span
import booking.modules.booking.domain.models.WindowData
import booking.platform.infrastructure.ktor.BODY_PREFIX
import booking.platform.infrastructure.ktor.jsonStrings
import java.time.Duration
import java.time.Instant

const val STEP_MINUTES = 30L
private val STEP: Duration = Duration.ofMinutes(STEP_MINUTES)

/** The opening span that holds the whole [slot], if any. */
fun WindowData.openingFor(slot: Span): Span? = openings.firstOrNull { it.contains(slot) }

/** Advisors free for the whole slot, in id order. */
fun WindowData.freeAdvisors(slot: Span): List<AdvisorId> = advisors
    .filter { a -> a.shifts.any { it.contains(slot) } && a.leave.none { it.overlaps(slot) } }
    .filter { a -> a.booked.none { it.overlaps(slot) } }
    .map { it.id }

/** The `nearby` times as public response metadata; nothing when there are none. */
fun nearbyMetadata(times: List<Instant>): Map<String, String> =
    if (times.isEmpty()) emptyMap() else mapOf(BODY_PREFIX + "nearby" to jsonStrings(times.map { "$it" }))

/**
 * Start times on the 30-minute grid where the whole [duration] fits with some advisor. The grid starts at the start
 * of each opening span. With [within], only starts inside that span are listed.
 */
fun WindowData.freeStarts(duration: Duration, now: Instant, within: Span? = null): List<Instant> =
    openings.flatMap { open ->
        generateSequence(open.start) { it.plus(STEP) }
            .takeWhile { it.plus(duration) <= open.end }
            .filter { within == null || (it >= within.start && it < within.end) }
            .filter { start ->
                val slot = Span(start, start.plus(duration))
                isBookable(slot, now) && freeAdvisors(slot).isNotEmpty()
            }
            .toList()
    }.distinct().sorted()

/** The [n] times closest to [to], earliest first. */
fun List<Instant>.nearest(to: Instant, n: Int): List<Instant> =
    sortedBy { Duration.between(to, it).abs() }.take(n).sorted()

/** The window without bookings: the exclusion constraint, not a read, decides who is free. */
fun WindowData.ignoringBookings() = WindowData(
    rules,
    openings,
    advisors.map { AdvisorDay(it.id, it.shifts, it.leave, emptyList()) },
)
