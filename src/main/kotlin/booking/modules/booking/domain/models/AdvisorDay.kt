package booking.modules.booking.domain.models

import booking.models.AdvisorId

// TODO: MS - Why do classes get created w/o enforceSchema?
/** One advisor's working spans, leave and bookings for the day. */
class AdvisorDay(val id: AdvisorId, val shifts: List<Span>, val leave: List<Span>, val booked: List<Span>)
