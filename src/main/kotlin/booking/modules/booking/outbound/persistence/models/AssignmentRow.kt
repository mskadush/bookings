package booking.modules.booking.outbound.persistence.models

import booking.models.BranchId
import booking.models.PermissionSet
import java.time.LocalDate
import java.time.ZoneId

/** One assignment row with the zone of its branch, so the caller can judge validity on the branch's own date. */
class AssignmentRow(
    val branchId: BranchId,
    val permissionSet: PermissionSet,
    val validFrom: LocalDate,
    val validTo: LocalDate,
    val zone: ZoneId,
)
