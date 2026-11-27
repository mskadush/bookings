package booking.modules.booking.domain

import booking.models.Assignment
import booking.models.BookingId
import booking.models.BranchId
import booking.models.Staff
import booking.modules.booking.outbound.persistence.assignmentsOf
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.branchOf
import booking.modules.booking.outbound.persistence.reading
import booking.modules.booking.outbound.persistence.rolesAt
import booking.platform.infrastructure.ktor.refusal
import booking.platform.infrastructure.persistence.Db
import io.ktor.http.HttpStatusCode
import java.time.Clock
import java.time.LocalDate

/** Who may act on which branch: the assignment rows behind a staff token's coarse role claim. */
class StaffAccessService(private val db: Db, private val clock: Clock) {
    /**
     * The branch a booking is on. An unknown booking is 409 `booking_not_found`, before any branch check.
     *
     * That is intentional: staff can see which bookings exist on any branch, by decision (Q10).
     */
    suspend fun branchOfBooking(bookingId: BookingId): BranchId = db.reading { branchOf(bookingId) }

    /** [subject] as staff of [branchId] today, or 403. A manager-only action needs the manager role. */
    suspend fun staffFor(subject: String, branchId: BranchId, manager: Boolean): Staff {
        val role = db.reading {
            val today = LocalDate.now(clock.withZone(branchInfo(branchId).zone))
            val roles = rolesAt(subject, branchId, today)
            if ("manager" in roles) "manager" else roles.firstOrNull()
        } ?: throw refusal(HttpStatusCode.Forbidden, "not_assigned")
        if (manager && role != "manager") throw refusal(HttpStatusCode.Forbidden, "manager_only")
        return Staff(subject, role)
    }

    /** The assignments of [subject] valid today, each on its branch's own date. */
    suspend fun assignments(subject: String): List<Assignment> = db.reading {
        assignmentsOf(subject)
            .filter {
                val today = LocalDate.now(clock.withZone(it.zone))
                today >= it.validFrom && today <= it.validTo
            }
            .map { Assignment(it.branchId, it.role) }
    }
}
