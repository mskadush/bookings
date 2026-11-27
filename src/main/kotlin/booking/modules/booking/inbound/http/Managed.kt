package booking.modules.booking.inbound.http

import booking.models.BranchId
import booking.modules.booking.domain.models.BookingOperation
import io.ktor.server.routing.RoutingContext
import za.skadush.framework.context.RequestContext
import za.skadush.framework.http.requestContext
import java.util.UUID

// The route's branch, once the caller is known to hold the operation's permission there.
internal class Managed(val ctx: RequestContext, val branchId: BranchId)

internal suspend fun RoutingContext.managed(policies: BranchPolicies, branch: UUID, op: BookingOperation): Managed {
    val ctx = requestContext()
    val branchId = BranchId(branch)
    policies.manage.check(ctx, branchId, op)
    return Managed(ctx, branchId)
}
