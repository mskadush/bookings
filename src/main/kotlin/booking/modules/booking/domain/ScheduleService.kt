package booking.modules.booking.domain

import booking.models.Advisor
import booking.models.AdvisorId
import booking.models.BranchId
import booking.models.Closure
import booking.models.ClosureId
import booking.models.Shift
import booking.models.ShiftId
import booking.models.SkillId
import booking.modules.booking.domain.models.Hours
import booking.modules.booking.domain.models.ShiftKind
import booking.modules.booking.domain.models.Span
import booking.modules.booking.outbound.persistence.BranchLock
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.LockMode
import booking.modules.booking.outbound.persistence.addClosure
import booking.modules.booking.outbound.persistence.addShift
import booking.modules.booking.outbound.persistence.advisorsOf
import booking.modules.booking.outbound.persistence.closures
import booking.modules.booking.outbound.persistence.grantSkill
import booking.modules.booking.outbound.persistence.putOpeningHours
import booking.modules.booking.outbound.persistence.reading
import booking.modules.booking.outbound.persistence.removeClosure
import booking.modules.booking.outbound.persistence.removeShift
import booking.modules.booking.outbound.persistence.revokeSkill
import booking.modules.booking.outbound.persistence.setActive
import booking.modules.booking.outbound.persistence.shiftsOf
import booking.platform.infrastructure.persistence.Db
import za.skadush.framework.context.RequestContext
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

    suspend fun grantSkill(ctx: RequestContext, branchId: BranchId, advisorId: AdvisorId, skillId: SkillId) =
        write(branchId) {
            grantSkill(advisorId, skillId)
            settle(ctx, advisorId)
        }

    suspend fun revokeSkill(ctx: RequestContext, branchId: BranchId, advisorId: AdvisorId, skillId: SkillId) =
        write(branchId) {
            revokeSkill(advisorId, skillId)
            settle(ctx, advisorId)
        }

    suspend fun setActive(ctx: RequestContext, branchId: BranchId, advisorId: AdvisorId, active: Boolean) =
        write(branchId) {
            setActive(advisorId, active)
            settle(ctx, advisorId)
        }

    suspend fun closures(ctx: RequestContext, branchId: BranchId, window: Span): List<Closure> =
        db.reading { closures(branchId, window) }

    suspend fun advisors(ctx: RequestContext, branchId: BranchId): List<Advisor> =
        db.reading { advisorsOf(branchId) }

    suspend fun shifts(ctx: RequestContext, branchId: BranchId, advisorId: AdvisorId, window: Span): List<Shift> =
        db.reading { shiftsOf(branchId, advisorId, window) }
}
