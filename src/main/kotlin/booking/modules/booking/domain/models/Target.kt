package booking.modules.booking.domain.models

import java.time.LocalDate

/** Where a booking goes: a time and its branch-local date. */
internal class Target(val slot: Span, val day: LocalDate)
