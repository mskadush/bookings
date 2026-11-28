package booking.modules.booking.domain

import booking.models.BranchId
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.outbound.events.BranchNotificationSource
import kotlinx.coroutines.flow.Flow
import za.skadush.framework.context.RequestContext

/** The live event stream of a branch, for the staff calendar. */
class BranchEventsService(private val source: BranchNotificationSource, private val access: StaffAccessService) {
    /** NOTIFY payloads of [branchId], and RESYNC after a reconnect. 403 before the stream opens if not allowed. */
    suspend fun events(ctx: RequestContext, branchId: BranchId): Flow<String> {
        access.ensure(ctx, Operations.StaffEventsStream, branchId)
        return source.events(branchId)
    }
}
