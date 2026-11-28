package booking.modules.booking.domain

import booking.models.AdvisorId
import booking.models.BranchId
import booking.models.Closure
import booking.models.ClosureId
import booking.models.Shift
import booking.models.ShiftId
import booking.modules.booking.domain.models.Hours
import booking.modules.booking.domain.models.ShiftKind
import booking.modules.booking.domain.models.Span
import booking.modules.booking.outbound.persistence.BranchLock
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.LockMode
import booking.modules.booking.outbound.persistence.addClosure
import booking.modules.booking.outbound.persistence.addShift
import booking.modules.booking.outbound.persistence.closures
import booking.modules.booking.outbound.persistence.countClosures
import booking.modules.booking.outbound.persistence.countShifts
import booking.modules.booking.outbound.persistence.page
import booking.modules.booking.outbound.persistence.putOpeningHours
import booking.modules.booking.outbound.persistence.removeClosure
import booking.modules.booking.outbound.persistence.removeShift
import booking.modules.booking.outbound.persistence.shiftsOf
import booking.platform.infrastructure.persistence.Db
import za.skadush.framework.context.RequestContext
import za.skadush.framework.models.PageResponse
import za.skadush.framework.models.SortSpec
import java.time.DayOfWeek

/**
 * Manager changes to a branch's schedule. Each write runs under the exclusive branch lock and then
 * reconciles the bookings it may have broken. Who may call it is decided by the route, not here, so [RequestContext]
 * is passed on to the reassign sweep only.
 */
@Suppress("UnusedParameter")
class ScheduleService(private val db: Db, private val lock: BranchLock, private val reassign: ReassignService) {
    private suspend fun <T> write(branchId: BranchId, block: BranchTx.() -> T): T =
        lock.run(branchId, LockMode.EXCLUSIVE, block)

    private fun BranchTx.settle(ctx: RequestContext, advisorId: AdvisorId? = null, within: Span? = null) {
        reassign.reconcile(ctx, this, advisorId, within)
    }

    suspend fun setOpeningHours(ctx: RequestContext, branchId: BranchId, day: DayOfWeek, hours: Hours) =
        write(branchId) {
            putOpeningHours(day, hours)
            settle(ctx)
        }

    suspend fun addClosure(ctx: RequestContext, branchId: BranchId, span: Span, reason: String): ClosureId =
        write(branchId) { addClosure(span, reason).also { settle(ctx, within = span) } }

    suspend fun removeClosure(ctx: RequestContext, branchId: BranchId, closureId: ClosureId) =
        write(branchId) {
            removeClosure(closureId)
            settle(ctx)
        }

    suspend fun addShift(
        ctx: RequestContext,
        branchId: BranchId,
        advisorId: AdvisorId,
        span: Span,
        kind: ShiftKind,
    ): ShiftId = write(branchId) { addShift(advisorId, span, kind).also { settle(ctx, advisorId) } }

    suspend fun removeShift(ctx: RequestContext, branchId: BranchId, advisorId: AdvisorId, shiftId: ShiftId) =
        write(branchId) {
            removeShift(advisorId, shiftId)
            settle(ctx, advisorId)
        }

    /** One page of the closures that overlap [window], oldest first. */
    suspend fun closures(
        ctx: RequestContext,
        branchId: BranchId,
        window: Span,
        page: Int?,
        size: Int?,
    ): PageResponse<Closure> = db.page(
        page, size, SortSpec.asc("period"), { closures(branchId, window, it) }, { countClosures(branchId, window) },
    )

    /** One page of the shifts and leave of [advisorId] that overlap [window], oldest first. */
    suspend fun shifts(
        ctx: RequestContext,
        branchId: BranchId,
        advisorId: AdvisorId,
        window: Span,
        page: Int?,
        size: Int?,
    ): PageResponse<Shift> = db.page(
        page, size, SortSpec.asc("period"),
        { shiftsOf(branchId, advisorId, window, it) }, { countShifts(branchId, advisorId, window) },
    )
}
