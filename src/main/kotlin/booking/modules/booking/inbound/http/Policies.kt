package booking.modules.booking.inbound.http

import booking.models.PermissionSet
import booking.platform.infrastructure.auth.CUSTOMER
import booking.platform.infrastructure.auth.STAFF
import booking.platform.infrastructure.auth.permissionSets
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
