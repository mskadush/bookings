package booking.modules.booking.inbound.http.models

import booking.modules.booking.domain.models.Span
import kotlinx.serialization.Serializable
import za.skadush.framework.models.InstantIsoSerializer
import java.time.Instant

/** One span the branch is open, as UTC instants. */
@Serializable
class OpeningSpanBody(
    @Serializable(with = InstantIsoSerializer::class) val from: Instant,
    @Serializable(with = InstantIsoSerializer::class) val to: Instant,
) {
    init {
        require(from < to) { "from must be before to" }
    }
}

/** The body's spans, earliest first. Fails with 400 when there are none or two of them overlap. */
fun List<OpeningSpanBody>.toSpans(): List<Span> {
    require(isNotEmpty()) { "at least one span is needed" }
    val spans = sortedBy { it.from }.map { Span(it.from, it.to) }
    require(spans.zipWithNext().none { (a, b) -> a.overlaps(b) }) { "spans must not overlap" }
    return spans
}
