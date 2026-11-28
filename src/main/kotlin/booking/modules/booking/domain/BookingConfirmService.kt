package booking.modules.booking.domain

import booking.models.AppointmentType
import booking.models.Booking
import booking.modules.booking.domain.models.BookingConfirmedEvent
import booking.modules.booking.domain.models.BranchInfo
import booking.modules.booking.domain.models.ConfirmRequest
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.domain.models.Span
import booking.modules.booking.outbound.events.BookingEventPublisher
import booking.modules.booking.outbound.persistence.BranchLock
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.LockMode
import booking.modules.booking.outbound.persistence.appointmentType
import booking.modules.booking.outbound.persistence.bookingOn
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.insertBooking
import booking.modules.booking.outbound.persistence.loadWindow
import booking.modules.booking.outbound.persistence.lockCustomer
import io.ktor.http.HttpStatusCode
import za.skadush.framework.context.RequestContext
import za.skadush.framework.models.ModulithException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

private const val NEARBY = 5

/** Makes bookings. */
class BookingConfirmService(
    private val lock: BranchLock,
    private val clock: Clock,
    private val events: BookingEventPublisher,
    private val access: StaffAccessService,
) {
    /**
     * The confirm transaction, in the spec's order.
     *
     * Branch FOR SHARE, customer FOR UPDATE, checks, insert, outbox and audit, then NOTIFY on commit.
     */
    suspend fun confirm(ctx: RequestContext, email: String, req: ConfirmRequest): Booking {
        access.ensure(ctx, Operations.BookingConfirm, req.branchId)

        return lock.run(req.branchId, LockMode.SHARED) { place(ctx, email, req) }
    }

    private fun BranchTx.place(ctx: RequestContext, email: String, req: ConfirmRequest): Booking {
        val start = req.start
        val type = appointmentType(req.typeId)
        val customerId = lockCustomer(ctx.userId, email)
        val branch = branchInfo(branchId)
        val day = branch.dayOf(start)
        val window = loadWindow(branchId, type.skillId, branch, branch.dayWindow(day))
        val slot = Span(start, start.plus(Duration.ofMinutes(type.durationMinutes.toLong())))
        val existing = bookingOn(customerId, day)
        if (existing != null) return replayOrRefuse(existing, req, slot)
        val now = clock.instant()
        window.requireBookable(slot, now)
        val booking = firstBooked(window.freeAdvisors(slot)) { insertBooking(customerId, it, type.id, slot, day) }
            ?: throw ModulithException(
                statusCode = HttpStatusCode.Conflict,
                errorCode = "slot_taken",
                displayMessage = "That time was just taken.",
                message = "No advisor was free for the slot at confirm",
                metadata = nearbyMetadata(nearbyTimes(type, branch, day, start, now)),
            )
        events.publish(this, BookingConfirmedEvent(booking.id, booking.version, "customer:$customerId"))
        return booking
    }

    // Reloaded: the winner of the race has committed since the first read.
    private fun BranchTx.nearbyTimes(
        type: AppointmentType,
        branch: BranchInfo,
        day: LocalDate,
        start: Instant,
        now: Instant,
    ) = loadWindow(branchId, type.skillId, branch, branch.dayWindow(day))
        .freeStarts(Duration.ofMinutes(type.durationMinutes.toLong()), now)
        .nearest(start, NEARBY)

    private fun replayOrRefuse(existing: Booking, req: ConfirmRequest, slot: Span): Booking =
        if (existing.branchId == req.branchId && existing.typeId == req.typeId &&
            existing.start == slot.start.toString()
        ) {
            existing
        } else {
            throw ModulithException(
                statusCode = HttpStatusCode.Conflict,
                errorCode = "one_booking_per_day",
                displayMessage = "You already have a booking that day.",
                message = "Customer holds a different live booking on this day than the confirm request",
            )
        }
}
