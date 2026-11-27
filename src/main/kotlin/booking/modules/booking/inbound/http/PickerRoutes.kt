package booking.modules.booking.inbound.http

import booking.models.AppointmentTypeId
import booking.models.BranchId
import booking.models.SkillId
import booking.modules.booking.domain.AvailabilityService
import booking.modules.booking.inbound.http.models.FreeTimesResponse
import booking.platform.infrastructure.ktor.day
import booking.platform.infrastructure.ktor.uuid
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

/** Picker routes: services, branches by skill, free times of a day. */
fun Route.pickerRoutes(availability: AvailabilityService) {
    get("/types") {
        call.respond(availability.types())
    }
    get("/branches") {
        val skill = SkillId(call.uuid("skill"))
        call.respond(availability.branches(skill, call.parameters["page"]?.toLong() ?: 0L))
    }
    get("/branches/{id}/free") {
        val free = availability.freeTimes(BranchId(call.uuid("id")), AppointmentTypeId(call.uuid("type")), call.day())
        call.respond(FreeTimesResponse(free.zone.id, free.starts.map { it.toString() }))
    }
}
