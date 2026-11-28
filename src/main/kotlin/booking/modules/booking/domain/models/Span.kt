package booking.modules.booking.domain.models

import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable
import za.skadush.framework.models.InstantIsoSerializer
import java.time.Duration
import java.time.Instant

/** A half-open time range: start included, end excluded. */
@Serializable
class Span(
    @Serializable(with = InstantIsoSerializer::class) val start: Instant,
    @Serializable(with = InstantIsoSerializer::class) val end: Instant,
) {
    init {
        requireValidDomain(serializer(), this)
        require(start < end) { "empty span $start..$end" }
    }

    fun overlaps(o: Span) = start < o.end && o.start < end

    fun contains(o: Span) = start <= o.start && o.end <= end

    fun length(): Duration = Duration.between(start, end)
}
