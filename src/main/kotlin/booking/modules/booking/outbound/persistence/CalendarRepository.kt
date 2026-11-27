package booking.modules.booking.outbound.persistence

import booking.models.Booking
import booking.models.BranchId
import booking.modules.booking.outbound.persistence.models.Bookings
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.LocalDate

/** The bookings of one branch on one local day, in time order. */
fun ReadTx.dayBookings(branchId: BranchId, day: LocalDate): List<Booking> = Bookings.selectAll()
    .where { (Bookings.branchId eq branchId.value) and (Bookings.localDate eq day) }
    .orderBy(Bookings.period to SortOrder.ASC, Bookings.id to SortOrder.ASC)
    .map { it.booking() }
