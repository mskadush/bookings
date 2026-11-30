package booking.modules.booking.domain

import booking.models.Assignment
import booking.models.BookingId
import booking.models.BranchId
import booking.modules.booking.domain.models.BookingOperation
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.outbound.persistence.assignmentsOf
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.branchOf
import booking.modules.booking.outbound.persistence.countAssignments
import booking.modules.booking.outbound.persistence.page
import booking.modules.booking.outbound.persistence.permissionSetsAt
import booking.modules.booking.outbound.persistence.permissionsOf
import booking.modules.booking.outbound.persistence.reading
import booking.models.PermissionSet
import booking.platform.infrastructure.auth.STAFF
import booking.platform.infrastructure.auth.permissionSets
import booking.platform.infrastructure.persistence.Db
import za.skadush.framework.authz.Ask
import za.skadush.framework.authz.Authorizer
import za.skadush.framework.authz.HeldPermissions
import za.skadush.framework.authz.PermissionId
import za.skadush.framework.context.RequestContext
import za.skadush.framework.models.PageResponse
import za.skadush.framework.models.SortSpec
import java.time.Clock
import java.time.LocalDate

// What a staff caller holds on one branch today, read before the synchronous authorizer runs.
private class Held(val permissions: Set<PermissionId>)

private val STAFF_PERMISSION_SETS = setOf(PermissionSet("staff"), PermissionSet("manager"))

private val authorizer = Authorizer<Held>(HeldPermissions { held, _ -> held.permissions })

/** Who may act on which branch: assignment rows give the permission sets, the authorizer checks their permissions. */
class StaffAccessService(private val db: Db, private val clock: Clock) {
    /**
     * The branch a booking is on. An unknown booking is 409 `booking_not_found`, before any branch check.
     *
     * That is intentional: staff can see which bookings exist on any branch, by decision (Q10).
     */
    suspend fun branchOfBooking(bookingId: BookingId): BranchId = db.reading { branchOf(bookingId) }

    /**
     * The authorizer, asked at the entry of every service function that acts on a branch: the caller may run [op] on
     * [branchId] if an assignment valid there today holds the operation's permission, else 403
     * `forbidden_<permission>`.
     * An operation with no permission (the customer ones) passes, and needs no branch; the gate already checked the
     * caller's kind.
     */
    suspend fun ensure(ctx: RequestContext, op: BookingOperation, branchId: BranchId? = null) {
        val permission = op.permission ?: return
        requireNotNull(branchId) { "Operation ${op.id} needs a permission, so it needs a branch" }
        val held = if (claimsStaff(ctx)) {
            db.reading {
                val today = LocalDate.now(clock.withZone(branchInfo(branchId).zone))
                permissionsOf(permissionSetsAt(ctx.userId, branchId, today)).map { PermissionId(it) }.toSet()
            }
        } else {
            emptySet()
        }
        authorizer.ensure(Ask(Held(held), permission, branchId.value.toString()))
    }

    // A staff token must also claim a staff permission set, as the gate used to check; a customer token holds none.
    private fun claimsStaff(ctx: RequestContext) =
        ctx.caller.kind == STAFF && ctx.permissionSets.any { it in STAFF_PERMISSION_SETS }

    /** One page of the assignments of the caller valid today, each on its branch's own date, by branch. */
    suspend fun assignments(ctx: RequestContext, page: Int?, size: Int?): PageResponse<Assignment> {
        ensure(ctx, Operations.StaffMe)

        val subject = ctx.userId
        val now = clock.instant()
        return db.page(
            page, size, SortSpec.asc("branch"), { assignmentsOf(subject, now, it) }, { countAssignments(subject, now) },
        ).map { Assignment(it.branchId, it.permissionSet.name) }
    }
}
