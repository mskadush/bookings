package booking.modules.booking.domain

import booking.models.BranchId
import booking.modules.booking.outbound.events.BranchNotificationSource
import kotlinx.coroutines.flow.Flow

/** The live event stream of a branch, for the staff calendar. */
class BranchEventsService(private val source: BranchNotificationSource) {
    /** NOTIFY payloads of [branchId], and RESYNC after a reconnect. */
    fun events(branchId: BranchId): Flow<String> = source.events(branchId)
}
