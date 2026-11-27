package booking.modules.booking.domain

import booking.models.Booking
import booking.models.BookingId
import booking.modules.booking.domain.models.BookingCancelledEvent
import booking.modules.booking.domain.models.BookingFinishedEvent
import booking.modules.booking.domain.models.BookingRescheduledEvent
import booking.modules.booking.domain.models.Span
import booking.modules.booking.domain.models.Target
import booking.modules.booking.outbound.events.BookingEventPublisher
import booking.modules.booking.outbound.persistence.BranchLock
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.LockMode
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.branchOf
import booking.modules.booking.outbound.persistence.loadDay
import booking.modules.booking.outbound.persistence.lockedRow
import booking.modules.booking.outbound.persistence.models.BookingRow
import booking.modules.booking.outbound.persistence.moveBooking
import booking.modules.booking.outbound.persistence.reading
import booking.modules.booking.outbound.persistence.setStatus
import booking.platform.infrastructure.auth.CUSTOMER
import booking.platform.infrastructure.auth.who
import booking.platform.infrastructure.ktor.notFound
import booking.platform.infrastructure.persistence.Db
import za.skadush.framework.context.RequestContext
import java.time.Clock
import java.time.Instant

private const val NEARBY = 5

/** Cancels, finishes and reschedules existing bookings. Every change is a version-checked write. */
class BookingChangeService(
    private val db: Db,
    private val lock: BranchLock,
    private val clock: Clock,
    private val events: BookingEventPublisher,
) {
    /** Customer or staff cancels. The time frees at once. */
    suspend fun cancel(ctx: RequestContext, id: BookingId, version: Int): Booking = inBranchOf(id) {
        val cancelled = setStatus(lockRow(id, version, ctx), "CANCELLED")
        events.publish(this, BookingCancelledEvent(cancelled.id, cancelled.version, ctx.who()))
        cancelled
    }

    /** Staff close a past booking as COMPLETED or NO_SHOW. Both keep the time. */
    suspend fun finish(ctx: RequestContext, id: BookingId, version: Int, status: String): Booking {
        if (status != "COMPLETED" && status != "NO_SHOW") throw conflict("bad_status")
        return inBranchOf(id) {
            val row = lockRow(id, version, ctx)
            if (row.slot.end > clock.instant()) throw conflict("not_past")
            val done = setStatus(row, status)
            events.publish(this, BookingFinishedEvent(done.id, done.version, ctx.who(), status))
            done
        }
    }

    /** Moves the booking to [start], keeping its advisor when free. Same rules and 409 as a confirm. */
    suspend fun reschedule(ctx: RequestContext, id: BookingId, version: Int, start: Instant): Booking =
        inBranchOf(id) {
            val row = lockRow(id, version, ctx)
            val duration = row.slot.length()
            val branch = branchInfo(branchId)
            val slot = Span(start, start.plus(duration))
            val day = loadDay(branchId, row.skillId, branch, start.atZone(branch.zone).toLocalDate())
            val now = clock.instant()
            day.rejection(slot, now)?.let { throw conflict(it) }
            val advisors = day.ignoringBookings().freeAdvisors(slot).sortedBy { it != row.view.advisorId }
            val to = Target(slot, day.day)
            val moved = firstBooked(advisors) { moveBooking(row, it, to) }
                ?: throw conflict("slot_taken", day.freeStarts(duration, now).nearest(start, NEARBY))
            events.publish(this, BookingRescheduledEvent(moved.id, moved.version, ctx.who()))
            moved
        }

    // The branch comes from the booking row, then its lock is taken before the booking row itself.
    private suspend fun <T> inBranchOf(id: BookingId, block: BranchTx.() -> T): T =
        lock.run(db.reading { branchOf(id) }, LockMode.SHARED, block)

    // A stale version is re-read by the client, never retried.
    private fun BranchTx.lockRow(id: BookingId, version: Int, ctx: RequestContext): BookingRow {
        val row = lockedRow(id)?.takeUnless { ctx.caller.kind == CUSTOMER && ctx.userId != it.subject }
            ?: throw notFound("booking")
        val refusal = when {
            row.view.version != version -> conflict("stale_version")
            row.view.status != "CONFIRMED" -> conflict("not_confirmed")
            else -> null
        }
        if (refusal != null) throw refusal
        return row
    }
}
