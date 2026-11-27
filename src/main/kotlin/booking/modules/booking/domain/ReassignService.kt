package booking.modules.booking.domain

import booking.modules.booking.domain.models.Actor
import booking.modules.booking.domain.models.DayData
import booking.modules.booking.domain.models.Span
import booking.modules.booking.domain.models.Target
import booking.modules.booking.outbound.persistence.BOOKING_ROWS
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.LOCK_BOOKING
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.loadDay
import booking.modules.booking.outbound.persistence.models.BookingRow
import booking.modules.booking.outbound.persistence.models.Bookings
import booking.modules.booking.outbound.persistence.row
import booking.platform.infrastructure.ktor.day
import booking.platform.infrastructure.persistence.columns.overlaps
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val HORIZON_DAYS = 3650L
private const val NEARBY_STARTS = 3

/**
 * Brings every future CONFIRMED booking of the branch back in line with the schedule.
 *
 * A booking whose advisor can no longer take it moves to another advisor of the branch at the same time
 * (ADVISOR_CHANGED). If the branch is closed then, it moves to the nearest free time that day (RESCHEDULED).
 * Otherwise it is cancelled. Bookings still valid are skipped, so a rerun changes nothing and writes no rows.
 * Narrow it with [advisorId] (null is every advisor) and [within]. Returns how many bookings changed.
 */
fun BranchTx.reconcile(
    now: Instant,
    advisorId: UUID? = null,
    within: Span = Span(now, now.plus(Duration.ofDays(HORIZON_DAYS))),
): Int {
    val branch = branchInfo(branchId)
    val days = HashMap<Pair<UUID, String>, DayData>()
    val anyAdvisor = if (advisorId == null) Op.TRUE else Bookings.advisorId eq advisorId
    val rows = BOOKING_ROWS.selectAll()
        .where {
            (Bookings.branchId eq branchId) and (Bookings.status eq "CONFIRMED") and anyAdvisor and
                (Bookings.period overlaps within)
        }
        .orderBy(Bookings.id)
        .forUpdate(LOCK_BOOKING)
        .map { it.row() }
        .filter { it.slot.end > now }
    return rows.count { row ->
        val day = days.getOrPut(row.skillId to "${row.day}") { loadDay(branchId, row.skillId, branch, row.day) }
        val stillValid = day.isOpenFor(row.slot) && row.view.advisorId in day.ignoringBookings().freeAdvisors(row.slot)
        if (!stillValid) displace(row, day, now)
        !stillValid
    }
}

// The branch's opening hours cover the slot (freeAdvisors checks shifts and closures, not hours).
private fun DayData.isOpenFor(slot: Span) = openSpan()?.contains(slot) == true

private fun BranchTx.displace(row: BookingRow, day: DayData, now: Instant) {
    val open = day.ignoringBookings()
    val who = Actor.SYSTEM.label
    val isOpen = day.isOpenFor(row.slot)
    val sameTime = if (isOpen) {
        moveTo(row, Target(row.slot, row.day), open.freeAdvisors(row.slot), "ADVISOR_CHANGED", who)
    } else {
        null
    }
    val closed = !isOpen || day.closures.any { it.overlaps(row.slot) }
    if (sameTime == null && !(closed && moveToNearest(row, day, now))) setStatus(row, "CANCELLED", true, who)
}

private fun BranchTx.moveToNearest(row: BookingRow, day: DayData, now: Instant): Boolean {
    val length = row.slot.length()
    return day.freeStarts(length, now).nearest(row.slot.start, NEARBY_STARTS).any { start ->
        val slot = Span(start, start.plus(length))
        val advisors = day.ignoringBookings().freeAdvisors(slot)
        moveTo(row, Target(slot, row.day), advisors, "RESCHEDULED", Actor.SYSTEM.label) != null
    }
}
