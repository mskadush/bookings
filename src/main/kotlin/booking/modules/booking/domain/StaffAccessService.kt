package booking.modules.booking.domain

import booking.models.Assignment
import booking.models.BookingId
import booking.models.BranchId
import booking.models.PermissionSet
import booking.models.Staff
import booking.modules.booking.domain.models.BookingOperation
import booking.modules.booking.outbound.persistence.assignmentsOf
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.branchOf
import booking.modules.booking.outbound.persistence.countAssignments
import booking.modules.booking.outbound.persistence.page
import booking.modules.booking.outbound.persistence.permissionSetsAt
import booking.modules.booking.outbound.persistence.permissionsOf
import booking.modules.booking.outbound.persistence.reading
import booking.platform.infrastructure.persistence.Db
import za.skadush.framework.authz.Ask
import za.skadush.framework.authz.Authorizer
import za.skadush.framework.authz.HeldPermissions
import za.skadush.framework.authz.PermissionId
import za.skadush.framework.models.PageResponse
import za.skadush.framework.models.SortSpec
import java.time.Clock
import java.time.LocalDate

// What a staff caller holds on one branch today, read before the synchronous authorizer runs.
private class Held(val permissions: Set<PermissionId>)

private val authorizer = Authorizer<Held>(HeldPermissions { held, _ -> held.permissions })

/** Who may act on which branch: assignment rows give the permission sets, the authorizer checks their permissions. */
class StaffAccessService(private val db: Db, private val clock: Clock) {
    /**
     * The branch a booking is on. An unknown booking is 409 `booking_not_found`, before any branch check.
     *
     * That is intentional: staff can see which bookings exist on any branch, by decision (Q10).
     */
    suspend fun branchOfBooking(bookingId: BookingId): BranchId = db.reading { branchOf(bookingId) }

    /** [subject] as staff running [op] on [branchId] today, or 403 `forbidden_<permission>`. */
    suspend fun staffFor(subject: String, branchId: BranchId, op: BookingOperation): Staff {
        val permission = checkNotNull(op.permission) { "${op.id} needs no staff permission" }
        val (sets, held) = db.reading {
            val today = LocalDate.now(clock.withZone(branchInfo(branchId).zone))
            val sets = permissionSetsAt(subject, branchId, today)
            sets to permissionsOf(sets).map { PermissionId(it) }.toSet()
        }
        // TODO: MS - Why don't we see the authorizer being called at the entry point of every service?
        authorizer.ensure(Ask(Held(held), permission, branchId.value.toString()))
        return Staff(subject, (if (PermissionSet("manager") in sets) PermissionSet("manager") else sets.first()).name)
    }

    /** One page of the assignments of [subject] valid today, each on its branch's own date, by branch. */
    suspend fun assignments(subject: String, page: Int?, size: Int?): PageResponse<Assignment> {
        val now = clock.instant()
        return db.page(
            page, size, SortSpec.asc("branch"), { assignmentsOf(subject, now, it) }, { countAssignments(subject, now) },
        ).map { Assignment(it.branchId, it.permissionSet.name) }
    }
}
