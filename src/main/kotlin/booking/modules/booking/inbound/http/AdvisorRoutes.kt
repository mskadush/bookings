package booking.modules.booking.inbound.http

import booking.models.AdvisorId
import booking.models.BranchId
import booking.models.ShiftId
import booking.models.SkillId
import booking.modules.booking.domain.AdvisorService
import booking.modules.booking.domain.ScheduleService
import booking.modules.booking.domain.models.Span
import booking.modules.booking.inbound.http.models.ActiveBody
import booking.modules.booking.inbound.http.models.IdBody
import booking.modules.booking.inbound.http.models.ShiftBody
import booking.modules.booking.inbound.http.resources.ActiveResource
import booking.modules.booking.inbound.http.resources.ShiftCreateResource
import booking.modules.booking.inbound.http.resources.ShiftResource
import booking.modules.booking.inbound.http.resources.SkillResource
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import za.skadush.framework.http.delete
import za.skadush.framework.http.post
import za.skadush.framework.http.put
import za.skadush.framework.http.receiveBody
import za.skadush.framework.http.requestContext
import kotlin.reflect.typeOf

/** Manager routes on one advisor: shifts, skills and the active switch. */
fun Route.advisorRoutes(schedule: ScheduleService, advisors: AdvisorService) {
    // TODO: MS - Please add some space between blocks of logic. it's hard to read a wall of text.
    // TODO: MS - ShiftCreateResource, etc. can be defines once and used to derive the name of the operation, no?
    post<ShiftCreateResource>(staffOnly, "schedule-shift:create", HttpStatusCode.Created) { r ->
        val ctx = requestContext()
        val body = receiveBody<ShiftBody>()
        val id = schedule.addShift(ctx, BranchId(r.branch), AdvisorId(r.advisor), Span(body.from, body.to), body.kind)
        call.respond(HttpStatusCode.Created, IdBody(id.value))
        // TODO: MS - can documented not read the generic from the post's return?
    }.documented<ShiftCreateResource>("createShift", typeOf<IdBody>(), typeOf<ShiftBody>(), HttpStatusCode.Created)
    // TODO: MS - Can we have documentation for the flow each route takes.
    delete<ShiftResource>(staffOnly, "schedule-shift:delete", HttpStatusCode.NoContent) { r ->
        val ctx = requestContext()
        schedule.removeShift(ctx, BranchId(r.branch), AdvisorId(r.advisor), ShiftId(r.shift))
        call.respond(HttpStatusCode.NoContent)
    }.documented<ShiftResource>("deleteShift", status = HttpStatusCode.NoContent)
    put<SkillResource>(staffOnly, "schedule-skill:put", HttpStatusCode.NoContent) { r ->
        val ctx = requestContext()
        advisors.grantSkill(ctx, BranchId(r.branch), AdvisorId(r.advisor), SkillId(r.skill))
        call.respond(HttpStatusCode.NoContent)
    }.documented<SkillResource>("grantSkill", status = HttpStatusCode.NoContent)
    delete<SkillResource>(staffOnly, "schedule-skill:delete", HttpStatusCode.NoContent) { r ->
        val ctx = requestContext()
        advisors.revokeSkill(ctx, BranchId(r.branch), AdvisorId(r.advisor), SkillId(r.skill))
        call.respond(HttpStatusCode.NoContent)
    }.documented<SkillResource>("revokeSkill", status = HttpStatusCode.NoContent)
    put<ActiveResource>(staffOnly, "schedule-active:put", HttpStatusCode.NoContent) { r ->
        val ctx = requestContext()
        advisors.setActive(ctx, BranchId(r.branch), AdvisorId(r.advisor), receiveBody<ActiveBody>().active)
        call.respond(HttpStatusCode.NoContent)
    }.documented<ActiveResource>("setAdvisorActive", request = typeOf<ActiveBody>(), status = HttpStatusCode.NoContent)
}
