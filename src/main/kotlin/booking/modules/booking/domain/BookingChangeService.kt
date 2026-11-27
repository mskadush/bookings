package booking.modules.booking.domain

import booking.models.Booking
import booking.models.BookingId
import booking.modules.booking.domain.models.Span
import booking.modules.booking.domain.models.Target
import booking.modules.booking.outbound.persistence.BOOKING_ROWS
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.LOCK_BOOKING
import booking.modules.booking.outbound.persistence.LockMode
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.branchOf
import booking.modules.booking.outbound.persistence.inBranchTx
import booking.modules.booking.outbound.persistence.loadDay
import booking.modules.booking.outbound.persistence.models.BookingRow
import booking.modules.booking.outbound.persistence.models.Bookings
import booking.modules.booking.outbound.persistence.moveTo
import booking.modules.booking.outbound.persistence.row
import booking.modules.booking.outbound.persistence.setStatus
import booking.platform.infrastructure.auth.CUSTOMER
import booking.platform.infrastructure.auth.who
import booking.platform.infrastructure.ktor.notFound
import booking.platform.infrastructure.persistence.Db
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import za.skadush.framework.context.RequestContext
import java.time.Clock
import java.time.Instant

private const val NEARBY = 5

private fun stale() = conflict("stale_version")

// Branch lock first (the caller), then the booking row. A stale version is re-read by the client, never retried.
private fun BranchTx.lockRow(id: BookingId, version: Int, ctx: RequestContext): BookingRow {
    val row = BOOKING_ROWS.selectAll()
        .where { (Bookings.id eq id.value) and (Bookings.branchId eq branchId.value) }
        .forUpdate(LOCK_BOOKING)
        .firstOrNull()?.row()
    val refusal = when {
        row == null || (ctx.caller.kind == CUSTOMER && ctx.userId != row.subject) -> notFound("booking")
        row.view.version != version -> stale()
        row.view.status != "CONFIRMED" -> conflict("not_confirmed")
        else -> null
    }
    if (refusal != null || row == null) throw refusal ?: notFound("booking")
    return row
}

/** Customer or staff cancels. The time frees at once. */
fun Db.cancel(ctx: RequestContext, id: BookingId, version: Int): Booking =
    inBranchTx(branchOf(id), LockMode.SHARED) { setStatus(lockRow(id, version, ctx), "CANCELLED", true, ctx.who()) }

/** Staff close a past booking as COMPLETED or NO_SHOW. Both keep the time. */
fun Db.finish(ctx: RequestContext, clock: Clock, id: BookingId, version: Int, status: String): Booking {
    if (status != "COMPLETED" && status != "NO_SHOW") throw conflict("bad_status")
    return inBranchTx(branchOf(id), LockMode.SHARED) {
        val row = lockRow(id, version, ctx)
        if (row.slot.end > clock.instant()) throw conflict("not_past")
        setStatus(row, status, false, ctx.who())
    }
}

/** Moves the booking to [start], keeping its advisor when free. Same rules and 409 as a confirm. */
fun Db.reschedule(ctx: RequestContext, clock: Clock, id: BookingId, version: Int, start: Instant): Booking =
    inBranchTx(branchOf(id), LockMode.SHARED) {
        val row = lockRow(id, version, ctx)
        val duration = row.slot.length()
        val branch = branchInfo(branchId)
        val slot = Span(start, start.plus(duration))
        val day = loadDay(branchId, row.skillId, branch, start.atZone(branch.zone).toLocalDate())
        val now = clock.instant()
        day.rejection(slot, now)?.let { throw conflict(it) }
        val advisors = day.ignoringBookings().freeAdvisors(slot).sortedBy { it != row.view.advisorId }
        moveTo(row, Target(slot, day.day), advisors, "RESCHEDULED", ctx.who())
            ?: throw conflict("slot_taken", day.freeStarts(duration, now).nearest(start, NEARBY))
    }
