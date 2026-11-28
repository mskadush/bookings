package booking.modules.booking.inbound.http

import booking.models.PermissionSet
import booking.platform.infrastructure.auth.CUSTOMER
import booking.platform.infrastructure.auth.STAFF
import booking.platform.infrastructure.auth.permissionSets
import za.skadush.framework.authz.Denial
import za.skadush.framework.authz.GatePolicy
import za.skadush.framework.context.RequestContext
import za.skadush.framework.http.Access
import za.skadush.framework.http.Endpoint
import za.skadush.framework.http.EndpointDefiner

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

private const val STAFF_REASON = "the service asks the authorizer for the permission, with the branch it loads"
private const val CUSTOMER_REASON = "a customer has no permissions; the service acts on the caller's own data"

/** Defines an endpoint for the staff routes: it needs a staff sign-in, and the service asks the authorizer. */
fun <I, O> EndpointDefiner.staff(action: String, body: suspend (RequestContext, I) -> O): Endpoint<I, O> =
    this(action, StaffSignedIn, STAFF_REASON, body)

/** Defines an endpoint for the customer routes: it needs a customer sign-in, and the service acts on their data. */
fun <I, O> EndpointDefiner.customer(action: String, body: suspend (RequestContext, I) -> O): Endpoint<I, O> =
    this(action, CustomerSignedIn, CUSTOMER_REASON, body)
