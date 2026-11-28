package booking.modules.booking.inbound.http

import booking.models.AdvisorId
import booking.models.BranchId
import booking.models.ShiftId
import booking.models.SkillId
import booking.modules.booking.domain.AdvisorService
import booking.modules.booking.domain.ScheduleService
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.domain.models.Span
import booking.modules.booking.inbound.http.models.ActiveBody
import booking.modules.booking.inbound.http.models.IdBody
import booking.modules.booking.inbound.http.models.ShiftBody
import booking.modules.booking.inbound.http.resources.ActiveResource
import booking.modules.booking.inbound.http.resources.ShiftCreateResource
import booking.modules.booking.inbound.http.resources.ShiftResource
import booking.modules.booking.inbound.http.resources.SkillResource
import booking.platform.infrastructure.ktor.Request
import booking.platform.infrastructure.ktor.rest
import booking.platform.infrastructure.ktor.restBody
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import za.skadush.framework.http.EndpointDefiner

/**
 * Manager routes on one advisor: shifts, skills and the active switch.
 *
 * - `POST shifts`: the service takes the exclusive branch lock, inserts the shift, then reconciles the advisor's
 *   confirmed bookings against the new schedule.
 * - `DELETE shifts/{shift}`: the same lock and reconcile after the shift is removed.
 * - `PUT` and `DELETE skills/{skill}`: the lock, the skill row is added or removed, then the reconcile.
 * - `PUT active`: the lock, the switch is flipped, then the reconcile moves or cancels what the advisor can't keep.
 */
fun Route.advisorRoutes(schedule: ScheduleService, advisors: AdvisorService, define: EndpointDefiner) {
    val createShift = define.staff<Request<ShiftCreateResource, ShiftBody>, IdBody>(Operations.ShiftCreate) { ctx, r ->
        val advisor = AdvisorId(r.resource.advisor)
        val id = schedule.addShift(ctx, BranchId(r.resource.branch), advisor, Span(r.body.from, r.body.to), r.body.kind)

        IdBody(id.value)
    }
    val deleteShift = define.staff<ShiftResource, Unit>(Operations.ShiftDelete) { ctx, r ->
        schedule.removeShift(ctx, BranchId(r.branch), AdvisorId(r.advisor), ShiftId(r.shift))
    }
    val grantSkill = define.staff<SkillResource, Unit>(Operations.SkillPut) { ctx, r ->
        advisors.grantSkill(ctx, BranchId(r.branch), AdvisorId(r.advisor), SkillId(r.skill))
    }
    val revokeSkill = define.staff<SkillResource, Unit>(Operations.SkillDelete) { ctx, r ->
        advisors.revokeSkill(ctx, BranchId(r.branch), AdvisorId(r.advisor), SkillId(r.skill))
    }
    val setActive = define.staff<Request<ActiveResource, ActiveBody>, Unit>(Operations.ActivePut) { ctx, r ->
        advisors.setActive(ctx, BranchId(r.resource.branch), AdvisorId(r.resource.advisor), r.body.active)
    }

    restBody(HttpMethod.Post, serviceChecks, createShift, HttpStatusCode.Created)
    rest(HttpMethod.Delete, serviceChecks, deleteShift, HttpStatusCode.NoContent)
    rest(HttpMethod.Put, serviceChecks, grantSkill, HttpStatusCode.NoContent)
    rest(HttpMethod.Delete, serviceChecks, revokeSkill, HttpStatusCode.NoContent)
    restBody(HttpMethod.Put, serviceChecks, setActive, HttpStatusCode.NoContent)
}
