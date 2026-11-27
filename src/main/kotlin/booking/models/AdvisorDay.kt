package booking.models

import java.util.UUID

/** One advisor's working spans, leave and bookings for the day. */
data class AdvisorDay(val id: UUID, val shifts: List<Span>, val leave: List<Span>, val booked: List<Span>)
