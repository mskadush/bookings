package booking.modules.booking.domain

import booking.models.Booking
import booking.models.BookingId
import booking.models.BranchId
import booking.modules.booking.domain.models.BookingCancelledEvent
import booking.modules.booking.domain.models.BookingOperation
import booking.modules.booking.domain.models.BookingFinishedEvent
import booking.modules.booking.domain.models.BookingRescheduledEvent
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.domain.models.Span
import booking.modules.booking.domain.models.Target
import booking.modules.booking.outbound.events.BookingEventPublisher
import booking.modules.booking.outbound.persistence.BranchLock
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.LockMode
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.branchOf
import booking.modules.booking.outbound.persistence.loadWindow
import booking.modules.booking.outbound.persistence.lockedRow
import booking.modules.booking.outbound.persistence.models.BookingRow
import booking.modules.booking.outbound.persistence.moveBooking
import booking.modules.booking.outbound.persistence.reading
import booking.modules.booking.outbound.persistence.setStatus
import booking.platform.infrastructure.auth.CUSTOMER
import booking.platform.infrastructure.auth.who
import booking.platform.infrastructure.persistence.Db
import io.ktor.http.HttpStatusCode
import za.skadush.framework.context.RequestContext
import za.skadush.framework.models.ModulithException
import java.time.Clock
import java.time.Instant

private const val NEARBY = 5

/** Cancels, finishes and reschedules existing bookings. Every change is a version-checked write. */
class BookingChangeService(
    private val db: Db,
    private val lock: BranchLock,
    private val clock: Clock,
    private val events: BookingEventPublisher,
    private val access: StaffAccessService,
) {
    /** The customer cancels their own booking. The time frees at once. */
    suspend fun cancel(ctx: RequestContext, id: BookingId, version: Int): Booking {
        val branchId = db.reading { branchOf(id) }
        access.ensure(ctx, Operations.BookingCancel, branchId)

        return cancelIn(ctx, id, version, branchId)
    }

    /** Staff cancel a booking of a branch they hold the permission on. */
    suspend fun staffCancel(ctx: RequestContext, id: BookingId, version: Int): Booking {
        val branchId = db.reading { branchOf(id) }
        access.ensure(ctx, Operations.StaffBookingCancel, branchId)

        return cancelIn(ctx, id, version, branchId)
    }

    // The caller was already checked on this branch, so only the lock is taken here.
    private suspend fun cancelIn(ctx: RequestContext, id: BookingId, version: Int, branchId: BranchId): Booking =
        lock.run(branchId, LockMode.SHARED) {
            val cancelled = setStatus(lockRow(id, version, ctx), "CANCELLED")
            events.publish(this, BookingCancelledEvent(cancelled.id, cancelled.version, ctx.who()))
            cancelled
        }

    /** Staff close a past booking as COMPLETED or NO_SHOW. Both keep the time. */
    suspend fun finish(ctx: RequestContext, id: BookingId, version: Int, status: String): Booking {
        if (status != "COMPLETED" && status != "NO_SHOW") {
            throw ModulithException(
                statusCode = HttpStatusCode.Conflict,
                errorCode = "bad_status",
                displayMessage = "Choose completed or no-show.",
                message = "Finish status was neither COMPLETED nor NO_SHOW",
            )
        }
        return inBranchOf(ctx, id, Operations.StaffBookingStatus) {
            val row = lockRow(id, version, ctx)
            if (row.slot.end > clock.instant()) {
                throw ModulithException(
                    statusCode = HttpStatusCode.Conflict,
                    errorCode = "not_past",
                    displayMessage = "Only a past booking can be closed.",
                    message = "Booking end is still in the future at finish",
                )
            }
            val done = setStatus(row, status)
            events.publish(this, BookingFinishedEvent(done.id, done.version, ctx.who(), status))
            done
        }
    }

    /** Moves the booking to [start], keeping its advisor when free. Same rules and 409 as a confirm. */
    suspend fun reschedule(ctx: RequestContext, id: BookingId, version: Int, start: Instant): Booking =
        inBranchOf(ctx, id, Operations.BookingReschedule) {
            val row = lockRow(id, version, ctx)
            val duration = row.slot.length()
            val branch = branchInfo(branchId)
            val slot = Span(start, start.plus(duration))
            val day = branch.dayOf(start)
            val window = loadWindow(branchId, row.skillId, branch, branch.dayWindow(day))
            val now = clock.instant()
            window.requireBookable(slot, now)
            val advisors = window.ignoringBookings().freeAdvisors(slot).sortedBy { it != row.view.advisorId }
            val to = Target(slot, day)
            val moved = firstBooked(advisors) { moveBooking(row, it, to) }
                ?: throw ModulithException(
                    statusCode = HttpStatusCode.Conflict,
                    errorCode = "slot_taken",
                    displayMessage = "That time was just taken.",
                    message = "No advisor was free for the slot at reschedule",
                    metadata = nearbyMetadata(window.freeStarts(duration, now).nearest(start, NEARBY)),
                )
            events.publish(this, BookingRescheduledEvent(moved.id, moved.version, ctx.who()))
            moved
        }

    // The branch comes from the booking row, never the request: the authorizer asks about it, then its lock is taken
    // before the booking row itself.
    private suspend fun <T> inBranchOf(
        ctx: RequestContext,
        id: BookingId,
        op: BookingOperation,
        block: BranchTx.() -> T,
    ): T {
        val branchId = db.reading { branchOf(id) }
        access.ensure(ctx, op, branchId)

        return lock.run(branchId, LockMode.SHARED, block)
    }

    // A stale version is re-read by the client, never retried.
    private fun BranchTx.lockRow(id: BookingId, version: Int, ctx: RequestContext): BookingRow {
        val row = lockedRow(id)?.takeUnless { ctx.caller.kind == CUSTOMER && ctx.userId != it.subject }
            ?: throw ModulithException(
                statusCode = HttpStatusCode.Conflict,
                errorCode = "booking_not_found",
                displayMessage = "That booking does not exist.",
                message = "Booking is missing or belongs to another customer at lock",
            )
        val refusal = when {
            row.view.version != version -> ModulithException(
                    statusCode = HttpStatusCode.Conflict,
                    errorCode = "stale_version",
                    displayMessage = "The booking changed since you loaded it. Reload and try again.",
                    message = "Booking version differs from the version the client sent",
                )
            row.view.status != "CONFIRMED" -> ModulithException(
                    statusCode = HttpStatusCode.Conflict,
                    errorCode = "not_confirmed",
                    displayMessage = "Only a confirmed booking can change.",
                    message = "Booking status is not CONFIRMED at change",
                )
            else -> null
        }
        if (refusal != null) throw refusal
        return row
    }
}
