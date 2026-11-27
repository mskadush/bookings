package booking.models

import kotlinx.serialization.Serializable

/** A branch in the picker. */
@Serializable
class BranchSummary(val id: BranchId, val name: String)
