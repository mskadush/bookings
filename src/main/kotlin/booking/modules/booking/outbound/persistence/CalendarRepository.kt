package booking.modules.booking.outbound.persistence

import booking.models.Booking
import booking.models.BranchId
import booking.modules.booking.outbound.persistence.models.Bookings
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import za.skadush.framework.models.PageWindow
import java.time.LocalDate

private fun dayOf(branchId: BranchId, day: LocalDate) =
    Bookings.selectAll().where { (Bookings.branchId eq branchId.value) and (Bookings.localDate eq day) }

/** One page of the bookings of one branch on one local day, in time order. */
fun ReadTx.dayBookings(branchId: BranchId, day: LocalDate, window: PageWindow): List<Booking> =
    dayOf(branchId, day)
        .orderBy(Bookings.period to SortOrder.ASC, Bookings.id to SortOrder.ASC)
        .window(window)
        .map { it.booking() }

/** How many bookings the branch has on the local day. */
fun ReadTx.countDayBookings(branchId: BranchId, day: LocalDate): Long = dayOf(branchId, day).count()
