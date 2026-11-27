package booking

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import java.time.Clock
import java.time.LocalDate

private val STAFF_ROLES = setOf("staff", "manager")

private const val ASSIGNMENT_SQL = """
    SELECT role FROM staff_assignment
    WHERE staff_subject = ? AND branch_id = ? AND valid_from <= ? AND valid_to >= ?
    ORDER BY (role = 'manager') DESC LIMIT 1"""

/** A staff member checked against a branch: [role] is the one their assignment gives today. */
class Staff(val subject: String, val role: String)

private fun ApplicationCall.staffSubject(): String {
    val payload = principal<JWTPrincipal>()?.payload
    val subject: String = payload?.subject ?: throw ApiError(HttpStatusCode.Unauthorized, "bad_token")
    val claimed = payload.getClaim("roles").asList(String::class.java).orEmpty()
    if (claimed.none { it in STAFF_ROLES }) throw ApiError(HttpStatusCode.Forbidden, "no_staff_role")
    return subject
}

/**
 * Staff may act on [branchId] only with a coarse `roles` claim in the token and an assignment row valid today.
 *
 * Callers pass the branch loaded from the booking, never one the client sent. [manager] needs the manager role.
 */
suspend fun ApplicationCall.staffFor(db: Db, clock: Clock, branchId: Long, manager: Boolean = false): Staff {
    val subject = staffSubject()
    val role = db.reading { c ->
        val today = LocalDate.now(clock.withZone(c.branchInfo(branchId).zone))
        c.query(ASSIGNMENT_SQL, subject, branchId, today, today) { it.getString(1) }.firstOrNull()
    } ?: throw ApiError(HttpStatusCode.Forbidden, "not_assigned")
    if (manager && role != "manager") throw ApiError(HttpStatusCode.Forbidden, "manager_only")
    return Staff(subject, role)
}
