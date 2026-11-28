package booking.modules.booking.domain

import booking.models.Booking
import booking.models.BranchId
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.domain.models.Span
import booking.modules.booking.outbound.persistence.countWindowBookings
import booking.modules.booking.outbound.persistence.page
import booking.modules.booking.outbound.persistence.windowBookings
import booking.platform.infrastructure.persistence.Db
import za.skadush.framework.context.RequestContext
import za.skadush.framework.models.PageResponse
import za.skadush.framework.models.SortSpec

/** The staff calendar of a branch. */
class CalendarService(private val db: Db, private val access: StaffAccessService) {
    /** One page of the bookings that overlap [window], in time order. */
    suspend fun bookings(
        ctx: RequestContext,
        branchId: BranchId,
        window: Span,
        page: Int?,
        size: Int?,
    ): PageResponse<Booking> {
        access.ensure(ctx, Operations.StaffCalendarRead, branchId)

        return db.page(
            page, size, SortSpec.asc("period"),
            { windowBookings(branchId, window, it) }, { countWindowBookings(branchId, window) },
        )
    }
}
