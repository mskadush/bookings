package booking.modules.booking.inbound.http

import booking.models.Advisor
import booking.models.Closure
import booking.models.Shift
import booking.modules.booking.domain.models.Hours
import booking.modules.booking.domain.models.ShiftKind
import booking.modules.booking.domain.models.Span
import booking.modules.booking.domain.reconcile
import booking.modules.booking.inbound.http.models.ActiveBody
import booking.modules.booking.inbound.http.models.HoursBody
import booking.modules.booking.inbound.http.models.IdBody
import booking.modules.booking.inbound.http.models.SpanBody
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.LockMode
import booking.modules.booking.outbound.persistence.addClosure
import booking.modules.booking.outbound.persistence.addShift
import booking.modules.booking.outbound.persistence.blocking
import booking.modules.booking.outbound.persistence.grantSkill
import booking.modules.booking.outbound.persistence.inBranchTx
import booking.modules.booking.outbound.persistence.models.AdvisorShifts
import booking.modules.booking.outbound.persistence.models.AdvisorSkills
import booking.modules.booking.outbound.persistence.models.Advisors
import booking.modules.booking.outbound.persistence.models.Closures
import booking.modules.booking.outbound.persistence.putOpeningHours
import booking.modules.booking.outbound.persistence.reading
import booking.modules.booking.outbound.persistence.removeClosure
import booking.modules.booking.outbound.persistence.removeShift
import booking.modules.booking.outbound.persistence.revokeSkill
import booking.modules.booking.outbound.persistence.setActive
import booking.platform.infrastructure.ktor.ApiError
import booking.platform.infrastructure.ktor.int
import booking.platform.infrastructure.ktor.uuid
import booking.platform.infrastructure.persistence.Db
import booking.platform.infrastructure.persistence.columns.overlaps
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
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.util.UUID

private suspend fun <T> ApplicationCall.write(db: Db, clock: Clock, block: BranchTx.() -> T): T {
    val branchId = uuid("id")
    staffFor(db, clock, branchId, manager = true)
    return blocking { db.inBranchTx(branchId, LockMode.EXCLUSIVE, block) }
}

private suspend fun <T> ApplicationCall.manage(db: Db, clock: Clock, block: JdbcTransaction.(UUID) -> T): T {
    val branchId = uuid("id")
    staffFor(db, clock, branchId, manager = true)
    return db.reading { block(branchId) }
}

// The date window of a read: both bounds are required instants.
private fun ApplicationCall.window() = Span(
    Instant.parse(parameters["from"].orEmpty()),
    Instant.parse(parameters["to"].orEmpty()),
)

private fun SpanBody.span() = Span(Instant.parse(from), Instant.parse(to))

/** Manager routes that change a schedule. Each runs under the exclusive branch lock, then reconciles bookings. */
fun Route.scheduleRoutes(db: Db, clock: Clock) {
    route("/staff/branches/{id}") {
        put("/opening-hours/{dow}") {
            val body = call.receive<HoursBody>()
            val day = DayOfWeek.of(call.int("dow"))
            val hours = Hours(LocalTime.parse(body.open), LocalTime.parse(body.close))
            call.write(db, clock) {
                putOpeningHours(day, hours)
                reconcile(clock.instant())
            }
            call.respond(HttpStatusCode.NoContent)
        }
        post("/closures") {
            val body = call.receive<SpanBody>()
            val id = call.write(db, clock) {
                addClosure(body.span(), body.reason).also { reconcile(clock.instant(), within = body.span()) }
            }
            call.respond(HttpStatusCode.Created, IdBody(id))
        }
        delete("/closures/{closure}") {
            val closureId = call.uuid("closure")
            call.write(db, clock) {
                removeClosure(closureId)
                reconcile(clock.instant())
            }
            call.respond(HttpStatusCode.NoContent)
        }
        scheduleReads(db, clock)
        advisorRoutes(db, clock)
    }
}

/** Manager reads for the schedule screen: closures, advisors and one advisor's shifts in a window. */
private fun Route.scheduleReads(db: Db, clock: Clock) {
    get("/closures") {
        val window = call.window()
        call.respond(
            call.manage(db, clock) { branch ->
                Closures.selectAll()
                    .where { (Closures.branchId eq branch) and (Closures.period overlaps window) }
                    .orderBy(Closures.period to SortOrder.ASC, Closures.id to SortOrder.ASC)
                    .map {
                        val span = it[Closures.period]
                        Closure(it[Closures.id], "${span.start}", "${span.end}", it[Closures.reason])
                    }
            },
        )
    }
    get("/advisors") {
        call.respond(call.manage(db, clock) { branch -> advisorsOf(branch) })
    }
    get("/advisors/{advisor}/shifts") {
        val advisorId = call.uuid("advisor")
        val window = call.window()
        call.respond(
            call.manage(db, clock) { branch ->
                val here = (Advisors.id eq advisorId) and (Advisors.branchId eq branch)
                if (Advisors.selectAll().where { here }.empty()) throw ApiError.notFound("advisor")
                AdvisorShifts.selectAll()
                    .where { (AdvisorShifts.advisorId eq advisorId) and (AdvisorShifts.period overlaps window) }
                    .orderBy(AdvisorShifts.period to SortOrder.ASC, AdvisorShifts.id to SortOrder.ASC)
                    .map {
                        val span = it[AdvisorShifts.period]
                        Shift(it[AdvisorShifts.id], it[AdvisorShifts.kind], "${span.start}", "${span.end}")
                    }
            },
        )
    }
}

private fun advisorsOf(branchId: UUID): List<Advisor> {
    val advisors = Advisors.selectAll().where { Advisors.branchId eq branchId }.orderBy(Advisors.id).toList()
    val skills = AdvisorSkills.selectAll()
        .where { AdvisorSkills.advisorId inList advisors.map { it[Advisors.id] } }
        .orderBy(AdvisorSkills.skillId)
        .groupBy({ it[AdvisorSkills.advisorId] }, { it[AdvisorSkills.skillId] })
    return advisors.map {
        Advisor(it[Advisors.id], it[Advisors.staffSubject], it[Advisors.active], skills[it[Advisors.id]].orEmpty())
    }
}

private fun Route.advisorRoutes(db: Db, clock: Clock) {
    route("/advisors/{advisor}") {
        post("/shifts") {
            val body = call.receive<SpanBody>()
            val advisorId = call.uuid("advisor")
            val kind = ShiftKind.valueOf(body.kind)
            val id = call.write(db, clock) {
                addShift(advisorId, body.span(), kind).also { reconcile(clock.instant(), advisorId) }
            }
            call.respond(HttpStatusCode.Created, IdBody(id))
        }
        delete("/shifts/{shift}") {
            val advisorId = call.uuid("advisor")
            val shiftId = call.uuid("shift")
            call.write(db, clock) {
                removeShift(advisorId, shiftId)
                reconcile(clock.instant(), advisorId)
            }
            call.respond(HttpStatusCode.NoContent)
        }
        put("/skills/{skill}") {
            val advisorId = call.uuid("advisor")
            val skillId = call.uuid("skill")
            call.write(db, clock) {
                grantSkill(advisorId, skillId)
                reconcile(clock.instant(), advisorId)
            }
            call.respond(HttpStatusCode.NoContent)
        }
        delete("/skills/{skill}") {
            val advisorId = call.uuid("advisor")
            val skillId = call.uuid("skill")
            call.write(db, clock) {
                revokeSkill(advisorId, skillId)
                reconcile(clock.instant(), advisorId)
            }
            call.respond(HttpStatusCode.NoContent)
        }
        put("/active") {
            val body = call.receive<ActiveBody>()
            val advisorId = call.uuid("advisor")
            call.write(db, clock) {
                setActive(advisorId, body.active)
                reconcile(clock.instant(), advisorId)
            }
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
