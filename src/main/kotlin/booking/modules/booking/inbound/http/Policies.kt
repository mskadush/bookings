package booking.modules.booking.inbound.http

import booking.models.BranchId
import booking.models.Staff
import booking.modules.booking.domain.StaffAccessService
import booking.platform.infrastructure.ktor.refusal
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal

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
suspend fun ApplicationCall.staffFor(access: StaffAccessService, branchId: BranchId, manager: Boolean = false): Staff =
    access.staffFor(staffSubject(), branchId, manager)
