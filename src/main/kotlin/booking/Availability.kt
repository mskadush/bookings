package booking

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.exists
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId

private const val PAGE_SIZE = 10

/** A branch's time zone and booking rules. */
data class BranchInfo(val zone: ZoneId, val rules: Rules)

/** A bookable service: a duration and the skill it needs. */
@Serializable
data class AppointmentType(val id: Long, val name: String, val durationMinutes: Int, val skillId: Long)

/** A branch in the picker. */
@Serializable
data class BranchSummary(val id: Long, val name: String)

/** Free start times for one day, as UTC instants. */
@Serializable
data class FreeTimesResponse(val timeZone: String, val starts: List<String>)

private class ShiftRow(val advisorId: Long, val kind: String, val span: Span)

private fun ResultRow.type() = AppointmentType(
    this[AppointmentTypes.id], this[AppointmentTypes.name], this[AppointmentTypes.durationMinutes],
    this[AppointmentTypes.skillId],
)

// Advisors of a table's rows who hold the skill asked for; the caller filters branch, skill and activity.
private fun Table.withSkilledAdvisor(advisor: Column<Long>) =
    join(Advisors, JoinType.INNER, advisor, Advisors.id)
        .join(AdvisorSkills, JoinType.INNER, Advisors.id, AdvisorSkills.advisorId)

/** The zone and rules of a branch, or 404. Runs inside a transaction. */
fun branchInfo(branchId: Long): BranchInfo =
    Branches.join(Banks, JoinType.INNER, Branches.bankId, Banks.id)
        .select(Branches.timeZone, Banks.bookingWindowDays, Banks.minLeadMinutes)
        .where { Branches.id eq branchId }
        .firstOrNull()
        ?.let {
            val lead = Duration.ofMinutes(it[Banks.minLeadMinutes].toLong())
            BranchInfo(ZoneId.of(it[Branches.timeZone]), Rules(it[Banks.bookingWindowDays], lead))
        } ?: throw ApiError.notFound("branch")

/** The appointment type, or 422. Runs inside a transaction. */
fun appointmentType(id: Long): AppointmentType =
    AppointmentTypes.selectAll().where { AppointmentTypes.id eq id }.firstOrNull()?.type()
        ?: throw ApiError(HttpStatusCode.UnprocessableEntity, "unknown_type")

/** Reads the inputs of one branch, skill and local day. Runs inside a transaction. */
fun loadDay(branchId: Long, skillId: Long, branch: BranchInfo, day: LocalDate): DayData {
    val window = Span(day.atStartOfDay(branch.zone).toInstant(), day.plusDays(1).atStartOfDay(branch.zone).toInstant())
    val hours = OpeningHours.selectAll()
        .where { (OpeningHours.branchId eq branchId) and (OpeningHours.dayOfWeek eq day.dayOfWeek.value) }
        .firstOrNull()?.let { Hours(it[OpeningHours.openTime], it[OpeningHours.closeTime]) }
    val closures = Closures.select(Closures.period)
        .where { (Closures.branchId eq branchId) and (Closures.period overlaps window) }
        .map { it[Closures.period] }
    val skilled = (Advisors.branchId eq branchId) and (Advisors.active eq true) and (AdvisorSkills.skillId eq skillId)
    val ids = Advisors.join(AdvisorSkills, JoinType.INNER, Advisors.id, AdvisorSkills.advisorId)
        .select(Advisors.id).where { skilled }.orderBy(Advisors.id).map { it[Advisors.id] }
    val shifts = AdvisorShifts.withSkilledAdvisor(AdvisorShifts.advisorId)
        .select(AdvisorShifts.advisorId, AdvisorShifts.kind, AdvisorShifts.period)
        .where { skilled and (AdvisorShifts.period overlaps window) }
        .map { ShiftRow(it[AdvisorShifts.advisorId], it[AdvisorShifts.kind], it[AdvisorShifts.period]) }
    val booked = Bookings.withSkilledAdvisor(Bookings.advisorId)
        .select(Bookings.advisorId, Bookings.period)
        .where { skilled and (Bookings.status neq "CANCELLED") and (Bookings.period overlaps window) }
        .map { it[Bookings.advisorId] to it[Bookings.period] }
    val advisors = ids.map { id ->
        val mine = shifts.filter { it.advisorId == id }
        AdvisorDay(
            id,
            mine.filter { it.kind == "SHIFT" }.map { it.span },
            mine.filter { it.kind == "LEAVE" }.map { it.span },
            booked.filter { it.first == id }.map { it.second },
        )
    }
    return DayData(branch.zone, day, branch.rules, hours, closures, advisors)
}

// Branches with at least one active advisor who holds the skill, a page at a time.
private fun branchesWithSkill(skillId: Long, offset: Long): List<BranchSummary> {
    val staffed = Advisors.join(AdvisorSkills, JoinType.INNER, Advisors.id, AdvisorSkills.advisorId)
        .select(Advisors.id)
        .where {
            (Advisors.branchId eq Branches.id) and (Advisors.active eq true) and (AdvisorSkills.skillId eq skillId)
        }
    return Branches.selectAll().where { exists(staffed) }
        .orderBy(Branches.name to SortOrder.ASC, Branches.id to SortOrder.ASC).limit(PAGE_SIZE).offset(offset)
        .map { BranchSummary(it[Branches.id], it[Branches.name]) }
}

/** Picker routes: services, branches by skill, free times of a day. */
fun Route.pickerRoutes(db: Db, clock: Clock, cache: FreeTimesCache, viewed: (branchId: Long) -> Unit) {
    get("/types") {
        call.respond(db.reading { AppointmentTypes.selectAll().orderBy(AppointmentTypes.id).map { it.type() } })
    }
    get("/branches") {
        val skill = call.long("skill")
        val offset = (call.parameters["page"]?.toLong() ?: 0L) * PAGE_SIZE
        call.respond(db.reading { branchesWithSkill(skill, offset) })
    }
    get("/branches/{id}/free") {
        val branchId = call.long("id")
        val typeId = call.long("type")
        val day = call.day()
        call.respond(
            db.reading {
                viewed(branchId)
                val type = appointmentType(typeId)
                val data = cache.day(branchId, type.skillId, day) {
                    loadDay(branchId, type.skillId, branchInfo(branchId), day)
                }
                val starts = data.freeStarts(Duration.ofMinutes(type.durationMinutes.toLong()), clock.instant())
                FreeTimesResponse(data.zone.id, starts.map { it.toString() })
            },
        )
    }
}
