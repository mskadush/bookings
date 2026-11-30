package booking.models

import kotlinx.serialization.Serializable

/** One branch the caller works at today, with the permission set the assignment gives. */
@Serializable
class Assignment(val branchId: BranchId, val permissionSet: String)
