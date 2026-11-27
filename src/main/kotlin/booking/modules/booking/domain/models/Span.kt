package booking.modules.booking.domain.models

import java.time.Duration
import java.time.Instant

/** A half-open time range: start included, end excluded. */
class Span(val start: Instant, val end: Instant) {
    init {
        require(start < end) { "empty span $start..$end" }
    }

    fun overlaps(o: Span) = start < o.end && o.start < end

    fun contains(o: Span) = start <= o.start && o.end <= end

    fun length(): Duration = Duration.between(start, end)
}
