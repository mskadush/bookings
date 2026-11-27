package booking.modules.booking.inbound.http

import booking.models.BranchId
import booking.models.Staff
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.models.StaffAssignments
import booking.modules.booking.outbound.persistence.reading
import booking.platform.infrastructure.ktor.refusal
import booking.platform.infrastructure.persistence.Db
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.select
import java.time.Clock
import java.time.LocalDate

private val STAFF_ROLES = setOf("staff", "manager")

internal fun ApplicationCall.staffSubject(): String {
    val payload = principal<JWTPrincipal>()?.payload
    val subject: String = payload?.subject ?: throw refusal(HttpStatusCode.Unauthorized, "bad_token")
    val claimed = payload.getClaim("roles").asList(String::class.java).orEmpty()
    if (claimed.none { it in STAFF_ROLES }) throw refusal(HttpStatusCode.Forbidden, "no_staff_role")
    return subject
}

/**
 * Staff may act on [branchId] only with a coarse `roles` claim in the token and an assignment row valid today.
 *
 * Callers pass the branch loaded from the booking, never one the client sent. [manager] needs the manager role.
 */
suspend fun ApplicationCall.staffFor(db: Db, clock: Clock, branchId: BranchId, manager: Boolean = false): Staff {
    val subject = staffSubject()
    val role = db.reading {
        val today = LocalDate.now(clock.withZone(branchInfo(branchId).zone))
        val roles = StaffAssignments.select(StaffAssignments.role)
            .where {
                (StaffAssignments.staffSubject eq subject) and (StaffAssignments.branchId eq branchId.value) and
                    (StaffAssignments.validFrom lessEq today) and (StaffAssignments.validTo greaterEq today)
            }
            .map { it[StaffAssignments.role] }
        if ("manager" in roles) "manager" else roles.firstOrNull()
    } ?: throw refusal(HttpStatusCode.Forbidden, "not_assigned")
    if (manager && role != "manager") throw refusal(HttpStatusCode.Forbidden, "manager_only")
    return Staff(subject, role)
}
