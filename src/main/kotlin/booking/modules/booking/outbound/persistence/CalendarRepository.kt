package booking.modules.booking.outbound.persistence

import booking.models.Booking
import booking.models.BranchId
import booking.modules.booking.domain.models.Span
import booking.modules.booking.outbound.persistence.models.Bookings
import booking.platform.infrastructure.persistence.columns.overlaps
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import za.skadush.framework.models.PageWindow

private fun inWindow(branchId: BranchId, span: Span) =
    Bookings.selectAll().where { (Bookings.branchId eq branchId.value) and (Bookings.period overlaps span) }

/** One page of the bookings of one branch that overlap [span], in time order. */
fun ReadTx.windowBookings(branchId: BranchId, span: Span, window: PageWindow): List<Booking> =
    inWindow(branchId, span)
        .orderBy(Bookings.period to SortOrder.ASC, Bookings.id to SortOrder.ASC)
        .window(window)
        .map { it.booking() }

/** How many bookings of the branch overlap [span]. */
fun ReadTx.countWindowBookings(branchId: BranchId, span: Span): Long = inWindow(branchId, span).count()
