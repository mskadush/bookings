package booking.modules.booking.domain.models

import java.util.UUID

/** One advisor's working spans, leave and bookings for the day. */
class AdvisorDay(val id: UUID, val shifts: List<Span>, val leave: List<Span>, val booked: List<Span>)
