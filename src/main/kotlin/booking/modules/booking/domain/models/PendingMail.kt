package booking.modules.booking.domain.models

import java.time.Instant
import java.util.UUID

/** One claimed outbox row with what the mail needs: the event, the appointment start and the customer address. */
class PendingMail(val id: UUID, val event: String, val start: Instant, val email: String, val attempts: Int)
