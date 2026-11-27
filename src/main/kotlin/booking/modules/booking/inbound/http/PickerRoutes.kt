package booking.modules.booking.inbound.http

import booking.models.AppointmentTypeId
import booking.models.BranchId
import booking.models.SkillId
import booking.modules.booking.domain.freeStarts
import booking.modules.booking.inbound.http.models.FreeTimesResponse
import booking.modules.booking.outbound.persistence.PAGE_SIZE
import booking.modules.booking.outbound.persistence.appointmentType
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.branchesWithSkill
import booking.modules.booking.outbound.persistence.loadDay
import booking.modules.booking.outbound.persistence.models.AppointmentTypes
import booking.modules.booking.outbound.persistence.reading
import booking.modules.booking.outbound.persistence.type
import booking.platform.infrastructure.ktor.day
import booking.platform.infrastructure.ktor.uuid
import booking.platform.infrastructure.persistence.Db
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.Clock
import java.time.Duration

/** Picker routes: services, branches by skill, free times of a day. */
fun Route.pickerRoutes(db: Db, clock: Clock) {
    get("/types") {
        call.respond(db.reading { AppointmentTypes.selectAll().orderBy(AppointmentTypes.name).map { it.type() } })
    }
    get("/branches") {
        val skill = SkillId(call.uuid("skill"))
        val offset = (call.parameters["page"]?.toLong() ?: 0L) * PAGE_SIZE
        call.respond(db.reading { branchesWithSkill(skill, offset) })
    }
    get("/branches/{id}/free") {
        val branchId = BranchId(call.uuid("id"))
        val typeId = AppointmentTypeId(call.uuid("type"))
        val day = call.day()
        call.respond(
            db.reading {
                val type = appointmentType(typeId)
                val branch = branchInfo(branchId)
                val data = loadDay(branchId, type.skillId, branch, day)
                val starts = data.freeStarts(Duration.ofMinutes(type.durationMinutes.toLong()), clock.instant())
                FreeTimesResponse(branch.zone.id, starts.map { it.toString() })
            },
        )
    }
}
