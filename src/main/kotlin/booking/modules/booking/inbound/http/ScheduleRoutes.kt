package booking.modules.booking.inbound.http

import booking.models.AdvisorId
import booking.models.BranchId
import booking.models.ClosureId
import booking.models.ShiftId
import booking.models.SkillId
import booking.modules.booking.domain.AdvisorService
import booking.modules.booking.domain.ScheduleService
import booking.modules.booking.domain.StaffAccessService
import booking.modules.booking.domain.models.BookingOperation
import booking.modules.booking.domain.models.Hours
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.domain.models.ShiftKind
import booking.modules.booking.domain.models.Span
import booking.modules.booking.inbound.http.models.ActiveBody
import booking.modules.booking.inbound.http.models.HoursBody
import booking.modules.booking.inbound.http.models.IdBody
import booking.modules.booking.inbound.http.models.SpanBody
import booking.platform.infrastructure.auth.STAFF
import booking.platform.infrastructure.auth.requestContext
import booking.platform.infrastructure.ktor.int
import booking.platform.infrastructure.ktor.uuid
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import za.skadush.framework.context.RequestContext
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime

// The route's branch, once the caller is known to hold the operation's permission there.
private class Managed(val ctx: RequestContext, val branchId: BranchId)

private suspend fun ApplicationCall.managed(access: StaffAccessService, op: BookingOperation): Managed {
    val branchId = BranchId(uuid("id"))
    staffFor(access, branchId, op)
    return Managed(requestContext(STAFF), branchId)
}

// The date window of a read: both bounds are required instants.
private fun ApplicationCall.window() = Span(
    Instant.parse(parameters["from"].orEmpty()),
    Instant.parse(parameters["to"].orEmpty()),
)

private fun SpanBody.span() = Span(Instant.parse(from), Instant.parse(to))

/** Manager routes that change a schedule. Each runs under the exclusive branch lock, then reconciles bookings. */
fun Route.scheduleRoutes(access: StaffAccessService, schedule: ScheduleService, advisors: AdvisorService) {
    route("/staff/branches/{id}") {
        put("/opening-hours/{dow}") {
            val body = call.receive<HoursBody>()
            val day = DayOfWeek.of(call.int("dow"))
            val hours = Hours(LocalTime.parse(body.open), LocalTime.parse(body.close))
            val m = call.managed(access, Operations.HoursPut)
            schedule.setOpeningHours(m.ctx, m.branchId, day, hours)
            call.respond(HttpStatusCode.NoContent)
        }
        post("/closures") {
            val body = call.receive<SpanBody>()
            val m = call.managed(access, Operations.ClosureCreate)
            val id = schedule.addClosure(m.ctx, m.branchId, body.span(), body.reason)
            call.respond(HttpStatusCode.Created, IdBody(id.value))
        }
        delete("/closures/{closure}") {
            val closureId = ClosureId(call.uuid("closure"))
            val m = call.managed(access, Operations.ClosureDelete)
            schedule.removeClosure(m.ctx, m.branchId, closureId)
            call.respond(HttpStatusCode.NoContent)
        }
        scheduleReads(access, schedule, advisors)
        advisorRoutes(access, schedule, advisors)
    }
}

/** Manager reads for the schedule screen: closures, advisors and one advisor's shifts in a window. */
private fun Route.scheduleReads(access: StaffAccessService, schedule: ScheduleService, advisors: AdvisorService) {
    get("/closures") {
        val window = call.window()
        val m = call.managed(access, Operations.ClosureList)
        call.respond(schedule.closures(m.ctx, m.branchId, window))
    }
    get("/advisors") {
        val m = call.managed(access, Operations.AdvisorList)
        call.respond(advisors.advisors(m.ctx, m.branchId))
    }
    get("/advisors/{advisor}/shifts") {
        val advisorId = AdvisorId(call.uuid("advisor"))
        val window = call.window()
        val m = call.managed(access, Operations.ShiftList)
        call.respond(schedule.shifts(m.ctx, m.branchId, advisorId, window))
    }
}

private fun Route.advisorRoutes(access: StaffAccessService, schedule: ScheduleService, advisors: AdvisorService) {
    route("/advisors/{advisor}") {
        post("/shifts") {
            val body = call.receive<SpanBody>()
            val advisorId = AdvisorId(call.uuid("advisor"))
            val kind = ShiftKind.valueOf(body.kind)
            val m = call.managed(access, Operations.ShiftCreate)
            val id = schedule.addShift(m.ctx, m.branchId, advisorId, body.span(), kind)
            call.respond(HttpStatusCode.Created, IdBody(id.value))
        }
        delete("/shifts/{shift}") {
            val advisorId = AdvisorId(call.uuid("advisor"))
            val shiftId = ShiftId(call.uuid("shift"))
            val m = call.managed(access, Operations.ShiftDelete)
            schedule.removeShift(m.ctx, m.branchId, advisorId, shiftId)
            call.respond(HttpStatusCode.NoContent)
        }
        put("/skills/{skill}") {
            val advisorId = AdvisorId(call.uuid("advisor"))
            val skillId = SkillId(call.uuid("skill"))
            val m = call.managed(access, Operations.SkillPut)
            advisors.grantSkill(m.ctx, m.branchId, advisorId, skillId)
            call.respond(HttpStatusCode.NoContent)
        }
        delete("/skills/{skill}") {
            val advisorId = AdvisorId(call.uuid("advisor"))
            val skillId = SkillId(call.uuid("skill"))
            val m = call.managed(access, Operations.SkillDelete)
            advisors.revokeSkill(m.ctx, m.branchId, advisorId, skillId)
            call.respond(HttpStatusCode.NoContent)
        }
        put("/active") {
            val body = call.receive<ActiveBody>()
            val advisorId = AdvisorId(call.uuid("advisor"))
            val m = call.managed(access, Operations.ActivePut)
            advisors.setActive(m.ctx, m.branchId, advisorId, body.active)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
