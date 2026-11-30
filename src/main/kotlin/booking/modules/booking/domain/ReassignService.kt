package booking.modules.booking.domain

import booking.models.AdvisorId
import booking.models.Booking
import booking.models.BookingId
import booking.modules.booking.domain.models.AdvisorChangedEvent
import booking.modules.booking.domain.models.BookingCancelledEvent
import booking.modules.booking.domain.models.BookingEvent
import booking.modules.booking.domain.models.BookingRescheduledEvent
import booking.modules.booking.domain.models.BranchInfo
import booking.modules.booking.domain.models.Span
import booking.modules.booking.domain.models.Target
import booking.modules.booking.domain.models.WindowData
import booking.modules.booking.outbound.events.BookingEventPublisher
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.confirmedRows
import booking.modules.booking.outbound.persistence.loadWindow
import booking.modules.booking.outbound.persistence.models.BookingRow
import booking.modules.booking.outbound.persistence.moveBooking
import booking.modules.booking.outbound.persistence.setStatus
import booking.platform.infrastructure.auth.SYSTEM_WHO
import za.skadush.framework.context.RequestContext
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val HORIZON_DAYS = 3650L
private const val NEARBY_STARTS = 3
private const val RECONCILE_BATCH = 200

/** Brings the future bookings of a branch back in line with its schedule. */
class ReassignService(private val clock: Clock, private val events: BookingEventPublisher) {
    /**
     * Brings every future CONFIRMED booking of the branch back in line with the schedule.
     *
     * A booking whose advisor can no longer take it moves to another advisor of the branch at the same time
     * (ADVISOR_CHANGED). If the branch is not open then, it moves to the nearest free time of its branch day
     * (RESCHEDULED).
     * Otherwise it is cancelled. Bookings still valid are skipped, so a rerun changes nothing and writes no rows.
     * Narrow it with [advisorId] (null is every advisor) and [within]. Returns how many bookings changed.
     * The writes happen in [displace], one booking at a time, inside [tx]: `moveTo` and `moveToNearest` update the
     * row through `moveBooking`, a cancel goes through `setStatus`, and each change adds its audit and outbox rows
     * through [events]. This function itself only reads, so a rerun that finds nothing to do writes nothing.
     * The audit label stays "system" whoever asked, so [ctx] is not read yet.
     */
    @Suppress("UnusedParameter")
    fun reconcile(
        ctx: RequestContext,
        tx: BranchTx,
        advisorId: AdvisorId? = null,
        within: Span? = null,
    ): Int = with(tx) {
        val now = clock.instant()
        val branch = branchInfo(branchId)
        val days = HashMap<Pair<UUID, String>, WindowData>()
        val span = within ?: Span(now, now.plus(Duration.ofDays(HORIZON_DAYS)))
        var changed = 0
        var cursor: BookingId? = null
        do {
            val batch = confirmedRows(advisorId, span, cursor, RECONCILE_BATCH)
            changed += batch.filter { it.slot.end > now }.count { row ->
                val window = days.getOrPut(row.skillId.value to "${row.day}") {
                    loadWindow(branchId, row.skillId, branch, branch.dayWindow(row.day))
                }
                val stillValid = window.isOpenFor(row.slot) &&
                    row.view.advisorId in window.ignoringBookings().freeAdvisors(row.slot)
                if (!stillValid) displace(row, window, branch, now)
                !stillValid
            }
            cursor = batch.lastOrNull()?.view?.id
        } while (batch.size == RECONCILE_BATCH)
        changed
    }

    private fun BranchTx.displace(row: BookingRow, window: WindowData, branch: BranchInfo, now: Instant) {
        val open = window.ignoringBookings()
        val isOpen = window.isOpenFor(row.slot)
        val sameTime = if (isOpen) {
            val advisors = open.freeAdvisors(row.slot)
            moveTo(row, Target(row.slot, row.day), advisors) { AdvisorChangedEvent(it.id, it.version, SYSTEM_WHO) }
        } else {
            null
        }
        if (sameTime == null && !(!isOpen && moveToNearest(row, window, branch, now))) {
            val cancelled = setStatus(row, "CANCELLED")
            events.publish(this, BookingCancelledEvent(cancelled.id, cancelled.version, SYSTEM_WHO))
        }
    }

    private fun BranchTx.moveToNearest(row: BookingRow, window: WindowData, branch: BranchInfo, now: Instant): Boolean {
        val length = row.slot.length()
        return window.freeStarts(length, now).nearest(row.slot.start, NEARBY_STARTS).any { start ->
            val slot = Span(start, start.plus(length))
            val advisors = window.ignoringBookings().freeAdvisors(slot)
            moveTo(row, Target(slot, branch.dayOf(start)), advisors) {
                BookingRescheduledEvent(it.id, it.version, SYSTEM_WHO)
            } != null
        }
    }

    private fun BranchTx.moveTo(
        row: BookingRow,
        to: Target,
        advisors: List<AdvisorId>,
        event: (Booking) -> BookingEvent,
    ): Booking? = firstBooked(advisors) { moveBooking(row, it, to) }?.also { events.publish(this, event(it)) }
}

// An opening span covers the slot (freeAdvisors checks shifts and leave, not opening hours).
private fun WindowData.isOpenFor(slot: Span) = openingFor(slot) != null
