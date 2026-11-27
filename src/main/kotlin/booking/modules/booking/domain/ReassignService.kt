package booking.modules.booking.domain

import booking.models.AdvisorId
import booking.modules.booking.domain.models.DayData
import booking.modules.booking.domain.models.Span
import booking.modules.booking.domain.models.Target
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.confirmedRows
import booking.modules.booking.outbound.persistence.loadDay
import booking.modules.booking.outbound.persistence.models.BookingRow
import booking.modules.booking.outbound.persistence.moveTo
import booking.modules.booking.outbound.persistence.setStatus
import booking.platform.infrastructure.auth.SYSTEM_WHO
import za.skadush.framework.context.RequestContext
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val HORIZON_DAYS = 3650L
private const val NEARBY_STARTS = 3

/** Brings the future bookings of a branch back in line with its schedule. */
class ReassignService(private val clock: Clock) {
    /**
     * Brings every future CONFIRMED booking of the branch back in line with the schedule.
     *
     * A booking whose advisor can no longer take it moves to another advisor of the branch at the same time
     * (ADVISOR_CHANGED). If the branch is closed then, it moves to the nearest free time that day (RESCHEDULED).
     * Otherwise it is cancelled. Bookings still valid are skipped, so a rerun changes nothing and writes no rows.
     * Narrow it with [advisorId] (null is every advisor) and [within]. Returns how many bookings changed.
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
        val days = HashMap<Pair<UUID, String>, DayData>()
        val rows = confirmedRows(advisorId, within ?: Span(now, now.plus(Duration.ofDays(HORIZON_DAYS))), now)
        rows.count { row ->
            val day = days.getOrPut(row.skillId.value to "${row.day}") {
                loadDay(branchId, row.skillId, branch, row.day)
            }
            val stillValid = day.isOpenFor(row.slot) &&
                row.view.advisorId in day.ignoringBookings().freeAdvisors(row.slot)
            if (!stillValid) displace(row, day, now)
            !stillValid
        }
    }
}

// The branch's opening hours cover the slot (freeAdvisors checks shifts and closures, not hours).
private fun DayData.isOpenFor(slot: Span) = openSpan()?.contains(slot) == true

private fun BranchTx.displace(row: BookingRow, day: DayData, now: Instant) {
    val open = day.ignoringBookings()
    val isOpen = day.isOpenFor(row.slot)
    val sameTime = if (isOpen) {
        moveTo(row, Target(row.slot, row.day), open.freeAdvisors(row.slot), "ADVISOR_CHANGED", SYSTEM_WHO)
    } else {
        null
    }
    val closed = !isOpen || day.closures.any { it.overlaps(row.slot) }
    if (sameTime == null && !(closed && moveToNearest(row, day, now))) setStatus(row, "CANCELLED", true, SYSTEM_WHO)
}

private fun BranchTx.moveToNearest(row: BookingRow, day: DayData, now: Instant): Boolean {
    val length = row.slot.length()
    return day.freeStarts(length, now).nearest(row.slot.start, NEARBY_STARTS).any { start ->
        val slot = Span(start, start.plus(length))
        val advisors = day.ignoringBookings().freeAdvisors(slot)
        moveTo(row, Target(slot, row.day), advisors, "RESCHEDULED", SYSTEM_WHO) != null
    }
}
