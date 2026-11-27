package booking

import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

private const val SHORTEST_MINUTES = 30L
private const val LOOKAHEAD_DAYS = 3L

/** What a waiting customer wants: a type of appointment on a local day. The server picks the time. */
data class Want(val typeId: Long, val day: LocalDate)

/** A short hold on a slot for a waiting-room admit, until [expiresAt]. */
@Serializable
data class Admission(val bookingId: Long, val version: Int, val expiresAt: String)

/** A HELD booking as read: the view and when its hold ends. */
internal class Held(val view: BookingView, val expires: Instant?) {
    /** True while the hold has not run out at [now]. */
    fun live(now: Instant) = expires != null && expires > now
}

internal fun ResultRow.held() = Held(booking(), this[Bookings.holdExpiresAt])

/** The customer row for a login, created on first sight. Waiting-room joins need it before any booking exists. */
fun Db.ensureCustomer(who: Caller) {
    tx {
        Customers.insertIgnore {
            it[externalSubject] = who.subject
            it[email] = who.email
        }
    }
}

/**
 * Gives the customer the earliest free time of [want], as a HELD booking until [clock] plus [ttl].
 *
 * Same lock order and same constraints as a confirm: the exclusion constraint and the one-per-day index decide, so
 * however many admits run at once, no more HELD rows exist than there are free advisor times. Returns null when
 * nothing is free; throws 409 `one_booking_per_day` when the customer already has a booking that day.
 */
fun Db.hold(clock: Clock, ttl: Duration, branchId: Long, subject: String, want: Want): Admission? =
    inBranchTx(branchId, LockMode.SHARED) {
        val type = appointmentType(want.typeId)
        val customerId = Customers.select(Customers.id).where { Customers.externalSubject eq subject }
            .forUpdate(ForUpdateOption.ForUpdate).firstOrNull()?.get(Customers.id)
            ?: throw ApiError.notFound("customer")
        val day = loadDay(branchId, type.skillId, branchInfo(branchId), want.day)
        val now = clock.instant()
        val length = Duration.ofMinutes(type.durationMinutes.toLong())
        val expires = now.plus(ttl)
        day.freeStarts(length, now).firstNotNullOfOrNull { start ->
            val slot = Span(start, start.plus(length))
            day.freeAdvisors(slot).firstNotNullOfOrNull { tryHold(customerId, it, type.id, slot, day.day, expires) }
        }?.also { record(it.bookingId, "HELD", it.version, "customer:$customerId", listOf(want.day), mail = false) }
    }

// A savepoint lets the next advisor be tried after a clash aborts the statement.
private fun BranchTx.tryHold(
    customerId: Long,
    advisorId: Long,
    typeId: Long,
    slot: Span,
    day: LocalDate,
    expires: Instant,
): Admission? = try {
    val id = attempt {
        Bookings.insert {
            it[Bookings.customerId] = customerId
            it[Bookings.advisorId] = advisorId
            it[Bookings.branchId] = this@tryHold.branchId
            it[Bookings.typeId] = typeId
            it[period] = slot
            it[localDate] = day
            it[status] = "HELD"
            it[holdExpiresAt] = expires
        }[Bookings.id]
    }
    Admission(id, 1, "$expires")
} catch (e: ExposedSQLException) {
    when (e.violation) {
        Violation.OVERLAP -> null
        Violation.UNIQUE -> throw conflict("one_booking_per_day", cause = e)
        else -> throw e
    }
}

/**
 * HELD to CONFIRMED, for the customer the hold was made for. Mail, audit and NOTIFY as for any confirm.
 *
 * Refused with 409: `stale_version`, `not_held` (already swept or confirmed), `hold_expired` (past its time even if
 * the sweeper has not run yet), `hold_lost` (a closure or leave took the advisor's time since).
 */
fun Db.confirmHold(clock: Clock, id: Long, version: Int, subject: String): BookingView =
    inBranchTx(branchOf(id), LockMode.SHARED) {
        val found = BOOKING_ROWS.selectAll().where { (Bookings.id eq id) and (Bookings.branchId eq branchId) }
            .forUpdate(LOCK_BOOKING).firstOrNull()?.takeIf { it[Customers.externalSubject] == subject }
            ?: throw ApiError.notFound("booking")
        val row = found.row()
        val held = found.held()
        val refusal = when {
            row.view.version != version -> "stale_version"
            row.view.status != "HELD" -> "not_held"
            !held.live(clock.instant()) -> "hold_expired"
            else -> null
        }
        if (refusal != null) throw ApiError(HttpStatusCode.Conflict, refusal)
        val day = loadDay(branchId, row.skillId, branchInfo(branchId), row.day)
        if (row.view.advisorId !in day.ignoringBookings().freeAdvisors(row.slot)) {
            throw ApiError(HttpStatusCode.Conflict, "hold_lost")
        }
        promote(row.view, "customer:$subject")
    }

/**
 * The customer's own HELD booking met by a direct confirm for the same day. Returns the CONFIRMED booking when the
 * hold is the same request, still live and its advisor still [free]; throws 409 `one_booking_per_day` when it is live
 * but a different request. Otherwise the hold is dead: it is cancelled, and null says "book afresh".
 */
internal fun BranchTx.settleHold(held: Held, same: Boolean, free: List<Long>, now: Instant, who: String): BookingView? {
    if (held.live(now) && !same) throw conflict("one_booking_per_day")
    if (held.live(now) && held.view.advisorId in free) return promote(held.view, who)
    cancelHold(held.view, "system:hold-expired")
    return null
}

// HELD to CONFIRMED under the booking row lock the caller holds. A moved version means someone else changed the row.
private fun BranchTx.promote(view: BookingView, who: String): BookingView {
    val next = view.version + 1
    val rows = Bookings.update({ (Bookings.id eq view.id) and (Bookings.version eq view.version) }) {
        it[status] = "CONFIRMED"
        it[holdExpiresAt] = null
        it[version] = next
    }
    if (rows != 1) throw ApiError(HttpStatusCode.Conflict, "stale_version")
    record(view.id, "CONFIRMED", next, who, listOf(LocalDate.parse(view.localDate)))
    return view.copy(status = "CONFIRMED", version = next)
}

// HELD to CANCELLED, which frees the time and the day. No mail: the customer never confirmed.
private fun BranchTx.cancelHold(view: BookingView, who: String) {
    val next = view.version + 1
    Bookings.update({ (Bookings.id eq view.id) and (Bookings.version eq view.version) }) {
        it[status] = "CANCELLED"
        it[holdExpiresAt] = null
        it[version] = next
    }
    record(view.id, "CANCELLED", next, who, listOf(LocalDate.parse(view.localDate)), mail = false)
}

/**
 * Flips every hold that expired at or before [now] to CANCELLED, freeing its time. Returns how many.
 *
 * Rows are locked in id order, so two sweepers (one per outbox worker) never deadlock or flip a hold twice, and a
 * confirm racing the sweep either wins the row lock (then the hold is live to it) or loses it. No mail.
 */
fun Db.sweepExpiredHolds(now: Instant): Int {
    val branches = tx {
        Bookings.select(Bookings.branchId)
            .where { (Bookings.status eq "HELD") and (Bookings.holdExpiresAt lessEq now) }
            .withDistinct().map { it[Bookings.branchId] }
    }
    return branches.sumOf { branch ->
        inBranchTx(branch, LockMode.SHARED) {
            val due = Bookings.selectAll()
                .where {
                    (Bookings.branchId eq branch) and (Bookings.status eq "HELD") and
                        (Bookings.holdExpiresAt lessEq now)
                }
                .orderBy(Bookings.id).forUpdate(LOCK_BOOKING)
                .map { it.booking() }
            due.forEach { cancelHold(it, "system:hold-sweeper") }
            due.size
        }
    }
}

/**
 * Free (advisor, 30-minute start) pairs of the branch over the next days: the "free slots" the waiting room is
 * measured against. A 30-minute start is the finest grain, so a longer type needs fewer.
 */
fun Db.freeSlots(clock: Clock, branchId: Long): Long = tx {
    val branch = branchInfo(branchId)
    val now = clock.instant()
    val today = now.atZone(branch.zone).toLocalDate()
    val skills = Advisors.join(AdvisorSkills, JoinType.INNER, Advisors.id, AdvisorSkills.advisorId)
        .select(AdvisorSkills.skillId)
        .where { (Advisors.branchId eq branchId) and (Advisors.active eq true) }
        .withDistinct().map { it[AdvisorSkills.skillId] }
    val length = Duration.ofMinutes(SHORTEST_MINUTES)
    skills.sumOf { skill ->
        (0 until LOOKAHEAD_DAYS).sumOf { offset ->
            val day = loadDay(branchId, skill, branch, today.plusDays(offset))
            day.freeStarts(length, now).sumOf { day.freeAdvisors(Span(it, it.plus(length))).size.toLong() }
        }
    }
}
