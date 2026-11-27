package booking.modules.booking.domain

import booking.models.Booking
import booking.models.BranchId
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.dayBookings
import booking.modules.booking.outbound.persistence.reading
import booking.platform.infrastructure.persistence.Db
import java.time.Clock
import java.time.LocalDate

/** The staff calendar of a branch. */
class CalendarService(private val db: Db, private val clock: Clock) {
    /** The bookings of [day], or of the branch's today when [day] is null. */
    suspend fun day(branchId: BranchId, day: LocalDate?): List<Booking> = db.reading {
        dayBookings(branchId, day ?: LocalDate.now(clock.withZone(branchInfo(branchId).zone)))
    }
}
