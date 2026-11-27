@file:UseSerializers(UuidSerializer::class)

package booking

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.select
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

private val STAFF_ROLES = setOf("staff", "manager")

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
suspend fun ApplicationCall.staffFor(db: Db, clock: Clock, branchId: UUID, manager: Boolean = false): Staff {
    val subject = staffSubject()
    val role = db.reading {
        val today = LocalDate.now(clock.withZone(branchInfo(branchId).zone))
        val roles = StaffAssignments.select(StaffAssignments.role)
            .where {
                (StaffAssignments.staffSubject eq subject) and (StaffAssignments.branchId eq branchId) and
                    (StaffAssignments.validFrom lessEq today) and (StaffAssignments.validTo greaterEq today)
            }
            .map { it[StaffAssignments.role] }
        if ("manager" in roles) "manager" else roles.firstOrNull()
    } ?: throw ApiError(HttpStatusCode.Forbidden, "not_assigned")
    if (manager && role != "manager") throw ApiError(HttpStatusCode.Forbidden, "manager_only")
    return Staff(subject, role)
}

/** One branch the caller works at today, with the role the assignment gives. */
@Serializable
class Assignment(val branchId: UUID, val role: String)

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
                .map { Assignment(it[StaffAssignments.branchId], it[StaffAssignments.role]) }
        }
        call.respond(rows)
    }
}
