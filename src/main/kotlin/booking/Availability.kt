package booking

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.Serializable
import java.sql.Connection
import java.sql.ResultSet
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId

private const val PAGE_SIZE = 10

private const val BRANCH_SQL = """
    SELECT b.time_zone, k.booking_window_days, k.min_lead_minutes
    FROM branch b JOIN bank k ON k.id = b.bank_id WHERE b.id = ?"""
private const val TYPE_SQL = "SELECT id, name, duration_minutes, skill_id FROM appointment_type"
private const val HOURS_SQL =
    "SELECT open_time, close_time FROM opening_hours WHERE branch_id = ? AND day_of_week = ?"
private const val CLOSURES_SQL = """
    SELECT lower(period) AS lo, upper(period) AS hi
    FROM closure WHERE branch_id = ? AND period && tstzrange(?, ?, '[)')"""
private const val ADVISORS_SQL = """
    SELECT a.id FROM advisor a JOIN advisor_skill k ON k.advisor_id = a.id
    WHERE a.branch_id = ? AND a.active AND k.skill_id = ? ORDER BY a.id"""
private const val SHIFTS_SQL = """
    SELECT s.advisor_id, s.kind, lower(s.period) AS lo, upper(s.period) AS hi
    FROM advisor_shift s JOIN advisor a ON a.id = s.advisor_id JOIN advisor_skill k ON k.advisor_id = a.id
    WHERE a.branch_id = ? AND a.active AND k.skill_id = ? AND s.period && tstzrange(?, ?, '[)')"""
private const val BOOKED_SQL = """
    SELECT s.advisor_id, lower(s.period) AS lo, upper(s.period) AS hi
    FROM booking s JOIN advisor a ON a.id = s.advisor_id JOIN advisor_skill k ON k.advisor_id = a.id
    WHERE a.branch_id = ? AND a.active AND k.skill_id = ? AND s.status <> 'CANCELLED'
      AND s.period && tstzrange(?, ?, '[)')"""
private const val BRANCHES_SQL = """
    SELECT b.id, b.name FROM branch b WHERE EXISTS (
      SELECT 1 FROM advisor a JOIN advisor_skill k ON k.advisor_id = a.id
      WHERE a.branch_id = b.id AND a.active AND k.skill_id = ?)
    ORDER BY b.name, b.id LIMIT $PAGE_SIZE OFFSET ?"""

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

private fun ResultSet.span() = Span(
    getObject("lo", OffsetDateTime::class.java).toInstant(),
    getObject("hi", OffsetDateTime::class.java).toInstant(),
)

private fun ResultSet.type() =
    AppointmentType(getLong("id"), getString("name"), getInt("duration_minutes"), getLong("skill_id"))

/** The zone and rules of a branch, or 404. */
fun Connection.branchInfo(branchId: Long): BranchInfo =
    query(BRANCH_SQL, branchId) {
        val lead = Duration.ofMinutes(it.getLong("min_lead_minutes"))
        BranchInfo(ZoneId.of(it.getString("time_zone")), Rules(it.getInt("booking_window_days"), lead))
    }.firstOrNull() ?: throw ApiError.notFound("branch")

/** The appointment type, or 422. */
fun Connection.appointmentType(id: Long): AppointmentType =
    query("$TYPE_SQL WHERE id = ?", id) { it.type() }.firstOrNull()
        ?: throw ApiError(HttpStatusCode.UnprocessableEntity, "unknown_type")

/** Reads the inputs of one branch, skill and local day. */
fun Connection.loadDay(branchId: Long, skillId: Long, branch: BranchInfo, day: LocalDate): DayData {
    val from = day.atStartOfDay(branch.zone).toInstant()
    val to = day.plusDays(1).atStartOfDay(branch.zone).toInstant()
    val hours = query(HOURS_SQL, branchId, day.dayOfWeek.value) {
        Hours(it.getObject("open_time", LocalTime::class.java), it.getObject("close_time", LocalTime::class.java))
    }.firstOrNull()
    val closures = query(CLOSURES_SQL, branchId, from, to) { it.span() }
    val ids = query(ADVISORS_SQL, branchId, skillId) { it.getLong("id") }
    val shifts = query(SHIFTS_SQL, branchId, skillId, from, to) {
        ShiftRow(it.getLong("advisor_id"), it.getString("kind"), it.span())
    }
    val booked = query(BOOKED_SQL, branchId, skillId, from, to) { it.getLong("advisor_id") to it.span() }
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

/** Picker routes: services, branches by skill, free times of a day. */
fun Route.pickerRoutes(db: Db, clock: Clock, cache: FreeTimesCache = FreeTimesCache.NONE) {
    get("/types") {
        call.respond(db.reading { c -> c.query("$TYPE_SQL ORDER BY id") { it.type() } })
    }
    get("/branches") {
        val skill = call.long("skill")
        val offset = (call.parameters["page"]?.toLong() ?: 0L) * PAGE_SIZE
        call.respond(
            db.reading { c ->
                c.query(BRANCHES_SQL, skill, offset) { BranchSummary(it.getLong("id"), it.getString("name")) }
            },
        )
    }
    get("/branches/{id}/free") {
        val branchId = call.long("id")
        val typeId = call.long("type")
        val day = call.day()
        call.respond(
            cache.get(branchId, typeId, day) {
                db.reading { c ->
                    val type = c.appointmentType(typeId)
                    val branch = c.branchInfo(branchId)
                    val data = c.loadDay(branchId, type.skillId, branch, day)
                    val starts = data.freeStarts(Duration.ofMinutes(type.durationMinutes.toLong()), clock.instant())
                    FreeTimesResponse(branch.zone.id, starts.map { it.toString() })
                }
            },
        )
    }
}
