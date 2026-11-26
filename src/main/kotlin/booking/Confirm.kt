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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime

private const val NEARBY = 5
private const val EXCLUSION_VIOLATION = "23P01"
private const val UNIQUE_VIOLATION = "23505"

private const val INSERT_BOOKING = """
    INSERT INTO booking (customer_id, advisor_id, branch_id, type_id, period, local_date)
    VALUES (?, ?, ?, ?, tstzrange(?, ?, '[)'), ?) RETURNING id"""
private const val DAY_BOOKING = """
    SELECT id, branch_id, advisor_id, type_id, lower(period) AS lo, upper(period) AS hi, local_date, status, version
    FROM booking WHERE customer_id = ? AND local_date = ? AND status <> 'CANCELLED'"""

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

private fun ResultSet.booking() = BookingView(
    getLong("id"), getLong("branch_id"), getLong("advisor_id"), getLong("type_id"),
    getObject("lo", OffsetDateTime::class.java).toInstant().toString(),
    getObject("hi", OffsetDateTime::class.java).toInstant().toString(),
    getObject("local_date", LocalDate::class.java).toString(), getString("status"), getInt("version"),
)

private fun conflict(code: String, times: List<Instant> = emptyList(), cause: Throwable? = null): ApiError {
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
        val type = conn.appointmentType(req.typeId)
        val customerId = conn.lockCustomer(who)
        val branch = conn.branchInfo(branchId)
        val day = conn.loadDay(branchId, type.skillId, branch, start.atZone(branch.zone).toLocalDate())
        val slot = Span(start, start.plus(Duration.ofMinutes(type.durationMinutes.toLong())))
        val existing = conn.query(DAY_BOOKING, customerId, day.day) { it.booking() }.firstOrNull()
        if (existing != null) {
            replayOrRefuse(existing, req, slot)
        } else {
            val now = clock.instant()
            day.rejection(slot, now)?.let { throw ApiError(HttpStatusCode.UnprocessableEntity, it) }
            val booking = day.freeAdvisors(slot)
                .firstNotNullOfOrNull { tryInsert(customerId, it, type.id, slot, day.day) }
                ?: throw conflict("slot_taken", nearbyTimes(type, branch, day, start, now))
            record(booking, customerId)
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
) = conn.loadDay(branchId, type.skillId, branch, day.day)
        .freeStarts(Duration.ofMinutes(type.durationMinutes.toLong()), now)
        .nearest(start, NEARBY)

private fun replayOrRefuse(existing: BookingView, req: ConfirmRequest, slot: Span): BookingView =
    if (existing.branchId == req.branchId && existing.typeId == req.typeId && existing.start == slot.start.toString()) {
        existing
    } else {
        throw conflict("one_booking_per_day")
    }

private fun Connection.lockCustomer(who: Caller): Long {
    update(
        "INSERT INTO customer (external_subject, email) VALUES (?, ?) ON CONFLICT (external_subject) DO NOTHING",
        who.subject, who.email,
    )
    val sql = "SELECT id FROM customer WHERE external_subject = ? FOR UPDATE"
    return query(sql, who.subject) { it.getLong("id") }.single()
}

// A savepoint lets the next advisor be tried after a clash aborts the statement.
private fun BranchTx.tryInsert(
    customerId: Long,
    advisorId: Long,
    typeId: Long,
    slot: Span,
    day: LocalDate,
): BookingView? {
    val savepoint = conn.setSavepoint()
    return try {
        val id = conn.query(INSERT_BOOKING, customerId, advisorId, branchId, typeId, slot.start, slot.end, day) {
            it.getLong("id")
        }.single()
        conn.releaseSavepoint(savepoint)
        BookingView(id, branchId, advisorId, typeId, "${slot.start}", "${slot.end}", "$day", "CONFIRMED", 1)
    } catch (e: SQLException) {
        conn.rollback(savepoint)
        when (e.sqlState) {
            EXCLUSION_VIOLATION -> null
            UNIQUE_VIOLATION -> throw conflict("one_booking_per_day", cause = e)
            else -> throw e
        }
    }
}

// Same transaction as the booking. pg_notify is delivered only if it commits.
private fun BranchTx.record(booking: BookingView, customerId: Long) {
    val payload = buildJsonObject {
        put("bookingId", booking.id)
        put("branchId", branchId)
        put("event", "CONFIRMED")
    }.toString()
    conn.update(
        "INSERT INTO outbox (booking_id, event, version, payload) VALUES (?, 'CONFIRMED', ?, ?::jsonb)",
        booking.id, booking.version, payload,
    )
    conn.update(
        "INSERT INTO audit (booking_id, who, what) VALUES (?, ?, 'CONFIRMED')",
        booking.id, "customer:$customerId",
    )
    conn.query("SELECT pg_notify(?, ?)", "branch_$branchId", payload) { it.getString(1) }
}

/** `POST /bookings`: a replayed confirm answers 201 with the original booking. */
fun Route.confirmRoute(db: Db, clock: Clock) {
    post("/bookings") {
        val who = call.caller()
        val req = call.receive<ConfirmRequest>()
        call.respond(HttpStatusCode.Created, blocking { db.confirm(clock, who, req) })
    }
}
