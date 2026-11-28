package booking.modules.booking.inbound.http

import booking.models.BranchId
import booking.models.PermissionSet
import booking.modules.booking.domain.StaffAccessService
import booking.modules.booking.domain.models.BookingOperation
import booking.platform.infrastructure.auth.CUSTOMER
import booking.platform.infrastructure.auth.STAFF
import booking.platform.infrastructure.auth.permissionSets
import za.skadush.framework.authz.AuthzEngine
import za.skadush.framework.authz.DeferredPolicy
import za.skadush.framework.authz.Denial
import za.skadush.framework.authz.GatePolicy
import za.skadush.framework.context.RequestContext
import za.skadush.framework.http.Access

private val STAFF_PERMISSION_SETS = setOf(PermissionSet("staff"), PermissionSet("manager"))

/** The caller holds a token of the customer provider. */
data object CustomerSignedIn : GatePolicy {
    override val denial = Denial.Forbidden("forbidden_customer_only", "Sign in as a customer.")
    override suspend fun evaluate(ctx: RequestContext): Boolean = ctx.caller.kind == CUSTOMER
}

/** The caller holds a token of the staff provider that claims the staff or manager permission set. */
data object StaffSignedIn : GatePolicy {
    override val denial = Denial.Forbidden("no_staff_role", "Sign in as staff.")
    override suspend fun evaluate(ctx: RequestContext): Boolean =
        ctx.caller.kind == STAFF && ctx.permissionSets.any { it in STAFF_PERMISSION_SETS }
}

/** The access of the customer routes and of the routes that only need staff, as the verbs take it. */
val customers = Access.Policy(CustomerSignedIn)
val staffOnly = Access.Policy(StaffSignedIn)

/** The branch a staff caller wants to act on, and the operation they want to run there. */
class BranchAsk(val branchId: BranchId, val op: BookingOperation)

/**
 * Staff may run the operation on the branch: an assignment valid today there whose permission set holds the operation's
 * permission. The edge runs [StaffSignedIn] before the route knows the branch; the handler then calls [check] with the
 * branch it loaded, never one the client sent.
 */
abstract class BranchPolicy(
    private val access: StaffAccessService,
    private val engine: AuthzEngine,
) : DeferredPolicy<BranchAsk> {
    override val gate: GatePolicy = StaffSignedIn
    override val denial = StaffSignedIn.denial

    // staffFor refuses with its own `forbidden_<permission>` 403, so a false answer is never reached
    override suspend fun evaluate(ctx: RequestContext, params: BranchAsk): Boolean {
        access.staffFor(ctx.userId, params.branchId, params.op)
        return true
    }

    /** Throws the 403 unless [ctx] may run [op] on [branchId]. */
    suspend fun check(ctx: RequestContext, branchId: BranchId, op: BookingOperation) =
        engine.require(ctx, this, BranchAsk(branchId, op))
}

/** Read a branch's calendar and live events. */
class CanViewBranch(access: StaffAccessService, engine: AuthzEngine) : BranchPolicy(access, engine)

/** Cancel a booking or record how it ended. */
class CanChangeBooking(access: StaffAccessService, engine: AuthzEngine) : BranchPolicy(access, engine)

/** Read and change a branch's schedule: hours, closures, advisors, shifts. */
class CanManageSchedule(access: StaffAccessService, engine: AuthzEngine) : BranchPolicy(access, engine)

/** The branch policies the staff routes share, built once over the access service and the engine of the gate. */
class BranchPolicies(access: StaffAccessService, engine: AuthzEngine) {
    val view = CanViewBranch(access, engine)
    val change = CanChangeBooking(access, engine)
    val manage = CanManageSchedule(access, engine)
}
