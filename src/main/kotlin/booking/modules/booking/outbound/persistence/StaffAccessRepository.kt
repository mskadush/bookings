package booking.modules.booking.outbound.persistence

import booking.models.BranchId
import booking.models.PermissionSet
import booking.modules.booking.outbound.persistence.models.AssignmentRow
import booking.modules.booking.outbound.persistence.models.Branches
import booking.modules.booking.outbound.persistence.models.StaffAssignments
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.select
import java.time.LocalDate
import java.time.ZoneId

/** The permission sets [subject] holds at [branchId] on [today]. */
fun ReadTx.permissionSetsAt(subject: String, branchId: BranchId, today: LocalDate): List<PermissionSet> =
    StaffAssignments.select(StaffAssignments.permissionSet)
        .where {
            (StaffAssignments.staffSubject eq subject) and (StaffAssignments.branchId eq branchId.value) and
                (StaffAssignments.validFrom lessEq today) and (StaffAssignments.validTo greaterEq today)
        }
        .map { PermissionSet(it[StaffAssignments.permissionSet]) }

/** Every assignment row of [subject], valid or not, by branch. */
fun ReadTx.assignmentsOf(subject: String): List<AssignmentRow> =
    StaffAssignments.join(Branches, JoinType.INNER, StaffAssignments.branchId, Branches.id)
        .select(
            StaffAssignments.branchId, StaffAssignments.permissionSet, StaffAssignments.validFrom,
            StaffAssignments.validTo, Branches.timeZone,
        )
        .where { StaffAssignments.staffSubject eq subject }
        .orderBy(StaffAssignments.branchId)
        .map {
            AssignmentRow(
                BranchId(it[StaffAssignments.branchId]), PermissionSet(it[StaffAssignments.permissionSet]),
                it[StaffAssignments.validFrom],
                it[StaffAssignments.validTo], ZoneId.of(it[Branches.timeZone]),
            )
        }
