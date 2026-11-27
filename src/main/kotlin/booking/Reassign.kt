package booking

import java.time.Duration
import java.time.Instant

private const val HORIZON_DAYS = 3650L
private const val NEARBY_STARTS = 3

/**
 * Brings every future CONFIRMED booking of the branch back in line with the schedule.
 *
 * A booking whose advisor can no longer take it moves to another advisor of the branch at the same time
 * (ADVISOR_CHANGED). If the branch is closed then, it moves to the nearest free time that day (RESCHEDULED).
 * Otherwise it is cancelled. Bookings still valid are skipped, so a rerun changes nothing and writes no rows.
 * Narrow it with [advisorId] (0 is every advisor) and [within]. Returns how many bookings changed.
 */
fun BranchTx.reconcile(
    now: Instant,
    advisorId: Long = 0,
    within: Span = Span(now, now.plus(Duration.ofDays(HORIZON_DAYS))),
): Int {
    val branch = conn.branchInfo(branchId)
    val days = HashMap<Pair<Long, String>, DayData>()
    val rows = conn.query(
        "$ROW_SQL WHERE b.branch_id = ? AND b.status = 'CONFIRMED' AND (? = 0 OR b.advisor_id = ?) " +
            "AND b.period && tstzrange(?, ?, '[)') AND upper(b.period) > ? ORDER BY b.id FOR UPDATE OF b",
        branchId, advisorId, advisorId, within.start, within.end, now,
    ) { it.row() }
    return rows.count { row ->
        val day = days.getOrPut(row.skillId to "${row.day}") { conn.loadDay(branchId, row.skillId, branch, row.day) }
        val stillValid = row.view.advisorId in day.ignoringBookings().freeAdvisors(row.slot)
        if (!stillValid) displace(row, day, now)
        !stillValid
    }
}

private fun BranchTx.displace(row: Row, day: DayData, now: Instant) {
    val open = day.ignoringBookings()
    val who = Actor.SYSTEM.label
    val sameTime = moveTo(row, Target(row.slot, row.day), open.freeAdvisors(row.slot), "ADVISOR_CHANGED", who)
    val closed = day.closures.any { it.overlaps(row.slot) }
    if (sameTime == null && !(closed && moveToNearest(row, day, now))) setStatus(row, "CANCELLED", true, who)
}

private fun BranchTx.moveToNearest(row: Row, day: DayData, now: Instant): Boolean {
    val length = row.slot.length()
    return day.freeStarts(length, now).nearest(row.slot.start, NEARBY_STARTS).any { start ->
        val slot = Span(start, start.plus(length))
        val advisors = day.ignoringBookings().freeAdvisors(slot)
        moveTo(row, Target(slot, row.day), advisors, "RESCHEDULED", Actor.SYSTEM.label) != null
    }
}

/** The reassignment job for one advisor, safe to rerun after a crash. */
fun Db.reassignAdvisor(branchId: Long, advisorId: Long, now: Instant): Int =
    inBranchTx(branchId, LockMode.EXCLUSIVE) { reconcile(now, advisorId) }
