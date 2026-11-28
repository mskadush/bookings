package booking.modules.booking.inbound.http

import booking.models.PermissionSet
import booking.modules.booking.domain.models.BookingOperation
import booking.platform.infrastructure.auth.CUSTOMER
import booking.platform.infrastructure.auth.STAFF
import booking.platform.infrastructure.auth.permissionSets
import za.skadush.framework.authz.Denial
import za.skadush.framework.authz.GatePolicy
import za.skadush.framework.authz.SERVICE_AUTHORIZES
import za.skadush.framework.authz.ServiceAuthorizes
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

private const val CUSTOMER_REASON = "a customer has no permissions; the service acts on the caller's own data"

/** The access of the routes whose service asks the authorizer: the edge only needs a caller, the service decides. */
val serviceChecks = Access.Policy(ServiceAuthorizes, because = SERVICE_AUTHORIZES)

/**
 * Defines the endpoint of [op] for the staff routes. The service asks the authorizer, once, so the gate does not
 * check the same thing again.
 */
fun <I, O> EndpointDefiner.staff(op: BookingOperation, body: suspend (RequestContext, I) -> O): Endpoint<I, O> =
    this(op.id, ServiceAuthorizes, SERVICE_AUTHORIZES, body)

/** Defines the endpoint of [op] for the customer routes: a customer sign-in; the service acts on their data. */
fun <I, O> EndpointDefiner.customer(op: BookingOperation, body: suspend (RequestContext, I) -> O): Endpoint<I, O> =
    this(op.id, CustomerSignedIn, CUSTOMER_REASON, body)
