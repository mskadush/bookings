package booking

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

private const val NEARBY = 5

/** What the customer asks for: the advisor is chosen by the server. */
@Serializable
class ConfirmRequest(val branchId: Long, val typeId: Long, val start: String)

/** A booking as the API shows it. Times are UTC instants. */
@Serializable
data class BookingView(
    val id: Long,
    val branchId: Long,
    val advisorId: Long,
    val typeId: Long,
    val start: String,
    val end: String,
    val localDate: String,
    val status: String,
    val version: Int,
)

internal fun ResultRow.booking() = BookingView(
    this[Bookings.id], this[Bookings.branchId], this[Bookings.advisorId], this[Bookings.typeId],
    "${this[Bookings.period].start}", "${this[Bookings.period].end}", "${this[Bookings.localDate]}",
    this[Bookings.status], this[Bookings.version],
)

internal fun conflict(code: String, times: List<Instant> = emptyList(), cause: Throwable? = null): ApiError {
    val nearby = if (times.isEmpty()) emptyMap() else mapOf("nearby" to JsonArray(times.map { JsonPrimitive("$it") }))
    return ApiError(HttpStatusCode.Conflict, code, JsonObject(nearby), cause)
}

/**
 * The confirm transaction, in the spec's order.
 *
 * Branch FOR SHARE, customer FOR UPDATE, checks, insert, outbox and audit, then NOTIFY on commit.
 */
fun Db.confirm(clock: Clock, who: Caller, req: ConfirmRequest): BookingView =
    inBranchTx(req.branchId, LockMode.SHARED) {
        val start = Instant.parse(req.start)
        val type = appointmentType(req.typeId)
        val customerId = lockCustomer(who)
        val branch = branchInfo(branchId)
        val day = loadDay(branchId, type.skillId, branch, start.atZone(branch.zone).toLocalDate())
        val slot = Span(start, start.plus(Duration.ofMinutes(type.durationMinutes.toLong())))
        val now = clock.instant()
        val found = Bookings.selectAll()
            .where {
                (Bookings.customerId eq customerId) and (Bookings.localDate eq day.day) and
                    (Bookings.status neq "CANCELLED")
            }
            .forUpdate(LOCK_BOOKING)
            .firstOrNull()
        val existing = found?.booking()
        // The customer's own HELD row is confirmed in place when it is the same request and still good; otherwise
        // it is cancelled and this is a normal confirm.
        val settled = when {
            found == null || existing == null -> null
            existing.status == "HELD" -> {
                val free = day.ignoringBookings().freeAdvisors(slot)
                settleHold(found.held(), sameRequest(existing, req, slot), free, now, "customer:$customerId")
            }
            else -> replayOrRefuse(existing, req, slot)
        }
        if (settled != null) {
            settled
        } else {
            // A dead hold was just cancelled: read the day again so its time counts as free.
            val open = if (existing == null) day else loadDay(branchId, type.skillId, branch, day.day)
            open.rejection(slot, now)?.let { throw ApiError(HttpStatusCode.UnprocessableEntity, it) }
            val booking = open.freeAdvisors(slot)
                .firstNotNullOfOrNull { tryInsert(customerId, it, type.id, slot, day.day) }
                ?: throw conflict("slot_taken", nearbyTimes(type, branch, day, start, now))
            record(booking.id, "CONFIRMED", booking.version, "customer:$customerId", listOf(day.day))
            booking
        }
    }

// Reloaded: the winner of the race has committed since the first read.
private fun BranchTx.nearbyTimes(
    type: AppointmentType,
    branch: BranchInfo,
    day: DayData,
    start: Instant,
    now: Instant,
) = loadDay(branchId, type.skillId, branch, day.day)
    .freeStarts(Duration.ofMinutes(type.durationMinutes.toLong()), now)
    .nearest(start, NEARBY)

private fun sameRequest(existing: BookingView, req: ConfirmRequest, slot: Span) =
    existing.branchId == req.branchId && existing.typeId == req.typeId && existing.start == slot.start.toString()

private fun replayOrRefuse(existing: BookingView, req: ConfirmRequest, slot: Span): BookingView =
    if (sameRequest(existing, req, slot)) {
        existing
    } else {
        throw conflict("one_booking_per_day")
    }

// The customer row is created on first sight, then locked: one confirm per customer at a time.
private fun lockCustomer(who: Caller): Long {
    Customers.insertIgnore {
        it[externalSubject] = who.subject
        it[email] = who.email
    }
    return Customers.select(Customers.id).where { Customers.externalSubject eq who.subject }
        .forUpdate(ForUpdateOption.ForUpdate).single()[Customers.id]
}

// A savepoint lets the next advisor be tried after a clash aborts the statement.
private fun BranchTx.tryInsert(
    customerId: Long,
    advisorId: Long,
    typeId: Long,
    slot: Span,
    day: LocalDate,
): BookingView? = try {
    val id = attempt {
        Bookings.insert {
            it[Bookings.customerId] = customerId
            it[Bookings.advisorId] = advisorId
            it[Bookings.branchId] = this@tryInsert.branchId
            it[Bookings.typeId] = typeId
            it[period] = slot
            it[localDate] = day
        }[Bookings.id]
    }
    BookingView(id, branchId, advisorId, typeId, "${slot.start}", "${slot.end}", "$day", "CONFIRMED", 1)
} catch (e: ExposedSQLException) {
    when (e.violation) {
        Violation.OVERLAP -> null
        Violation.UNIQUE -> throw conflict("one_booking_per_day", cause = e)
        else -> throw e
    }
}

/** `POST /bookings`: a replayed confirm answers 201 with the original booking. */
fun Route.confirmRoute(db: Db, clock: Clock, gate: ConfirmGate) {
    post("/bookings") {
        val who = call.caller()
        val req = call.receive<ConfirmRequest>()
        gate.before(req.branchId)
        call.respond(HttpStatusCode.Created, gate.observe(req.branchId) { blocking { db.confirm(clock, who, req) } })
    }
}
