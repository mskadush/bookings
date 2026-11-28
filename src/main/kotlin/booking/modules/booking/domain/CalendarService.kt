package booking.modules.booking.domain

import booking.models.Booking
import booking.models.BranchId
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.countDayBookings
import booking.modules.booking.outbound.persistence.dayBookings
import booking.modules.booking.outbound.persistence.page
import booking.modules.booking.outbound.persistence.reading
import booking.platform.infrastructure.persistence.Db
import za.skadush.framework.context.RequestContext
import za.skadush.framework.models.PageResponse
import za.skadush.framework.models.SortSpec
import java.time.Clock
import java.time.LocalDate

/** The staff calendar of a branch. */
class CalendarService(private val db: Db, private val clock: Clock, private val access: StaffAccessService) {
    /** One page of the bookings of [day], or of the branch's today when [day] is null, in time order. */
    suspend fun day(
        ctx: RequestContext,
        branchId: BranchId,
        day: LocalDate?,
        page: Int?,
        size: Int?,
    ): PageResponse<Booking> {
        access.ensure(ctx, Operations.StaffCalendarRead, branchId)
        val date = day ?: db.reading { LocalDate.now(clock.withZone(branchInfo(branchId).zone)) }
        return db.page(
            page, size, SortSpec.asc("period"),
            { dayBookings(branchId, date, it) }, { countDayBookings(branchId, date) },
        )
    }
}
