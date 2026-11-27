package booking.modules.booking.outbound.persistence.models

import booking.models.Booking
import booking.modules.booking.domain.models.Span
import booking.modules.booking.domain.models.Target
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import java.time.LocalDate
import java.util.UUID

/** A booking row read under its lock. */
internal class BookingRow(
    val view: Booking,
    val slot: Span,
    val day: LocalDate,
    val skillId: UUID,
    val subject: String,
) {
    /** Matches this row only while its version is still the one read. */
    fun versionIs(): Op<Boolean> = (Bookings.id eq view.id) and (Bookings.version eq view.version)

    /** The booking after a move: one version up. */
    fun moved(advisorId: UUID, to: Target) = Booking(
        view.id, view.branchId, advisorId, view.typeId, "${to.slot.start}", "${to.slot.end}", "${to.day}",
        view.status, view.version + 1,
    )
}
