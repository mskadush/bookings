package booking.modules.booking.outbound.persistence

import booking.models.BranchId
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

/** One assignment row with the zone of its branch, so the caller can judge validity on the branch's own date. */
class AssignmentRow(
    val branchId: BranchId,
    val role: String,
    val validFrom: LocalDate,
    val validTo: LocalDate,
    val zone: ZoneId,
)

/** The roles [subject] holds at [branchId] on [today]. */
fun ReadTx.rolesAt(subject: String, branchId: BranchId, today: LocalDate): List<String> =
    StaffAssignments.select(StaffAssignments.role)
        .where {
            (StaffAssignments.staffSubject eq subject) and (StaffAssignments.branchId eq branchId.value) and
                (StaffAssignments.validFrom lessEq today) and (StaffAssignments.validTo greaterEq today)
        }
        .map { it[StaffAssignments.role] }

/** Every assignment row of [subject], valid or not, by branch. */
fun ReadTx.assignmentsOf(subject: String): List<AssignmentRow> =
    StaffAssignments.join(Branches, JoinType.INNER, StaffAssignments.branchId, Branches.id)
        .select(
            StaffAssignments.branchId, StaffAssignments.role, StaffAssignments.validFrom,
            StaffAssignments.validTo, Branches.timeZone,
        )
        .where { StaffAssignments.staffSubject eq subject }
        .orderBy(StaffAssignments.branchId)
        .map {
            AssignmentRow(
                BranchId(it[StaffAssignments.branchId]), it[StaffAssignments.role], it[StaffAssignments.validFrom],
                it[StaffAssignments.validTo], ZoneId.of(it[Branches.timeZone]),
            )
        }
