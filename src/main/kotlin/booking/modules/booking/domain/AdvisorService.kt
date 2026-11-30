package booking.modules.booking.domain

import booking.models.Advisor
import booking.models.AdvisorId
import booking.models.BranchId
import booking.models.SkillId
import booking.modules.booking.domain.models.BookingOperation
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.outbound.persistence.BranchLock
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.LockMode
import booking.modules.booking.outbound.persistence.advisorsOf
import booking.modules.booking.outbound.persistence.countAdvisors
import booking.modules.booking.outbound.persistence.grantSkill
import booking.modules.booking.outbound.persistence.page
import booking.modules.booking.outbound.persistence.revokeSkill
import booking.modules.booking.outbound.persistence.setActive
import booking.platform.infrastructure.persistence.Db
import za.skadush.framework.context.RequestContext
import za.skadush.framework.models.PageResponse
import za.skadush.framework.models.SortSpec

/**
 * Manager changes to a branch's advisors: skills and the on/off switch. Each write runs under the exclusive
 * branch lock and then reconciles that advisor's bookings. Each function asks the authorizer first.
 */
class AdvisorService(
    private val db: Db,
    private val lock: BranchLock,
    private val reassign: ReassignService,
    private val access: StaffAccessService,
) {
    // Authorizes, then runs [edit] under the exclusive lock and reconciles the advisor's bookings in the same
    // transaction: a skill or active change can leave a booking with an advisor who can no longer take it.
    private suspend fun change(
        ctx: RequestContext,
        op: BookingOperation,
        branchId: BranchId,
        advisorId: AdvisorId,
        edit: BranchTx.() -> Unit,
    ) {
        access.ensure(ctx, op, branchId)

        lock.run(branchId, LockMode.EXCLUSIVE) {
            edit()
            reassign.reconcile(ctx, this, advisorId)
        }
    }

    /** Gives the advisor a skill. */
    suspend fun grantSkill(ctx: RequestContext, branchId: BranchId, advisorId: AdvisorId, skillId: SkillId) =
        change(ctx, Operations.SkillPut, branchId, advisorId) { grantSkill(advisorId, skillId) }

    /** Takes a skill from the advisor. */
    suspend fun revokeSkill(ctx: RequestContext, branchId: BranchId, advisorId: AdvisorId, skillId: SkillId) =
        change(ctx, Operations.SkillDelete, branchId, advisorId) { revokeSkill(advisorId, skillId) }

    /** Switches the advisor on or off. */
    suspend fun setActive(ctx: RequestContext, branchId: BranchId, advisorId: AdvisorId, active: Boolean) =
        change(ctx, Operations.ActivePut, branchId, advisorId) { setActive(advisorId, active) }

    /** One page of the branch's advisors with their skills, by id. */
    suspend fun advisors(ctx: RequestContext, branchId: BranchId, page: Int?, size: Int?): PageResponse<Advisor> {
        access.ensure(ctx, Operations.AdvisorList, branchId)

        return db.page(page, size, SortSpec.asc("id"), { advisorsOf(branchId, it) }, { countAdvisors(branchId) })
    }
}
