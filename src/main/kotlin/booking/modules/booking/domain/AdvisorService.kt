package booking.modules.booking.domain

import booking.models.Advisor
import booking.models.AdvisorId
import booking.models.BranchId
import booking.models.SkillId
import booking.modules.booking.outbound.persistence.BranchLock
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.LockMode
import booking.modules.booking.outbound.persistence.advisorsOf
import booking.modules.booking.outbound.persistence.grantSkill
import booking.modules.booking.outbound.persistence.reading
import booking.modules.booking.outbound.persistence.revokeSkill
import booking.modules.booking.outbound.persistence.setActive
import booking.platform.infrastructure.persistence.Db
import za.skadush.framework.context.RequestContext

/**
 * Manager changes to a branch's advisors: skills and the on/off switch. Each write runs under the exclusive
 * branch lock and then reconciles that advisor's bookings. Who may call it is decided by the route, not here.
 */
@Suppress("UnusedParameter")
class AdvisorService(private val db: Db, private val lock: BranchLock, private val reassign: ReassignService) {
    private suspend fun <T> write(branchId: BranchId, block: BranchTx.() -> T): T =
        lock.run(branchId, LockMode.EXCLUSIVE, block)

    suspend fun grantSkill(ctx: RequestContext, branchId: BranchId, advisorId: AdvisorId, skillId: SkillId) =
    // TODO: MS - Why do we have to call reconcile after each db edit?
        write(branchId) {
            grantSkill(advisorId, skillId)
            reassign.reconcile(ctx, this, advisorId)
        }

    suspend fun revokeSkill(ctx: RequestContext, branchId: BranchId, advisorId: AdvisorId, skillId: SkillId) =
        write(branchId) {
            revokeSkill(advisorId, skillId)
            reassign.reconcile(ctx, this, advisorId)
        }

    suspend fun setActive(ctx: RequestContext, branchId: BranchId, advisorId: AdvisorId, active: Boolean) =
        write(branchId) {
            setActive(advisorId, active)
            reassign.reconcile(ctx, this, advisorId)
        }

    suspend fun advisors(ctx: RequestContext, branchId: BranchId): List<Advisor> =
        db.reading { advisorsOf(branchId) }
}
