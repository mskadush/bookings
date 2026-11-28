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
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.QueryBuilder
import org.jetbrains.exposed.v1.core.append
import org.jetbrains.exposed.v1.jdbc.selectAll
import za.skadush.framework.models.PageWindow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The permission sets [subject] holds at [branchId] on [today]. */
fun ReadTx.permissionSetsAt(subject: String, branchId: BranchId, today: LocalDate): Set<PermissionSet> =
    StaffAssignments.select(StaffAssignments.permissionSet)
        .where {
            (StaffAssignments.staffSubject eq subject) and (StaffAssignments.branchId eq branchId.value) and
                (StaffAssignments.validFrom lessEq today) and (StaffAssignments.validTo greaterEq today)
        }
        .map { PermissionSet(it[StaffAssignments.permissionSet]) }
        .toSet()

// True when [now], on the date of the branch's own zone, lies within the assignment's validity.
private class ValidAt(private val now: Instant) : Op<Boolean>() {
    override fun toQueryBuilder(queryBuilder: QueryBuilder) {
        queryBuilder {
            append("(timezone(", Branches.timeZone, ", '", now.toString(), "'::timestamptz)::date BETWEEN ")
            append(StaffAssignments.validFrom, " AND ", StaffAssignments.validTo, ")")
        }
    }
}

private fun assignmentsAt(subject: String, now: Instant) =
    StaffAssignments.join(Branches, JoinType.INNER, StaffAssignments.branchId, Branches.id)
        .selectAll()
        .where { (StaffAssignments.staffSubject eq subject) and ValidAt(now) }

/** One page of the assignments of [subject] valid at [now] on their branch's own date, by branch. */
fun ReadTx.assignmentsOf(subject: String, now: Instant, window: PageWindow): List<AssignmentRow> =
    assignmentsAt(subject, now)
        .orderBy(StaffAssignments.branchId)
        .window(window)
        .map {
            AssignmentRow(
                BranchId(it[StaffAssignments.branchId]), PermissionSet(it[StaffAssignments.permissionSet]),
                it[StaffAssignments.validFrom],
                it[StaffAssignments.validTo], ZoneId.of(it[Branches.timeZone]),
            )
        }

/** How many assignments of [subject] are valid at [now]. */
fun ReadTx.countAssignments(subject: String, now: Instant): Long = assignmentsAt(subject, now).count()
