package booking.modules.booking.inbound.http

import booking.models.Assignment
import booking.models.BranchId
import booking.modules.booking.outbound.persistence.models.Branches
import booking.modules.booking.outbound.persistence.models.StaffAssignments
import booking.modules.booking.outbound.persistence.reading
import booking.platform.infrastructure.persistence.Db
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.select
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/** `GET /staff/me`: the caller's assignments valid today, so the staff app never reads them from the token. */
fun Route.staffMeRoute(db: Db, clock: Clock) {
    get("/staff/me") {
        val subject = call.staffSubject()
        val rows = db.reading {
            StaffAssignments.join(Branches, JoinType.INNER, StaffAssignments.branchId, Branches.id)
                .select(
                    StaffAssignments.branchId, StaffAssignments.role, StaffAssignments.validFrom,
                    StaffAssignments.validTo, Branches.timeZone,
                )
                .where { StaffAssignments.staffSubject eq subject }
                .orderBy(StaffAssignments.branchId)
                .filter {
                    // "Today" is the branch's own date, as in staffFor.
                    val today = LocalDate.now(clock.withZone(ZoneId.of(it[Branches.timeZone])))
                    today >= it[StaffAssignments.validFrom] && today <= it[StaffAssignments.validTo]
                }
                .map { Assignment(BranchId(it[StaffAssignments.branchId]), it[StaffAssignments.role]) }
        }
        call.respond(rows)
    }
}
