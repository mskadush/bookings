package booking

import java.time.DayOfWeek

/** A shift is working time; leave is time off inside it. */
enum class ShiftKind { SHIFT, LEAVE }

/** Sets one weekday's hours. Every write here needs the exclusive branch lock. */
fun BranchTx.putOpeningHours(day: DayOfWeek, hours: Hours) {
    writeConn.update(
        """INSERT INTO opening_hours (branch_id, day_of_week, open_time, close_time) VALUES (?, ?, ?, ?)
           ON CONFLICT (branch_id, day_of_week)
           DO UPDATE SET open_time = EXCLUDED.open_time, close_time = EXCLUDED.close_time""",
        branchId, day.value, hours.open, hours.close,
    )
}

/** Adds a closure and returns its id. */
fun BranchTx.addClosure(span: Span, reason: String): Long =
    writeConn.query(
        "INSERT INTO closure (branch_id, period, reason) VALUES (?, tstzrange(?, ?, '[)'), ?) RETURNING id",
        branchId, span.start, span.end, reason,
    ) { it.getLong("id") }.single()

/** Removes a closure of this branch. */
fun BranchTx.removeClosure(closureId: Long) {
    val rows = writeConn.update("DELETE FROM closure WHERE id = ? AND branch_id = ?", closureId, branchId)
    if (rows == 0) throw ApiError.notFound("closure")
}

/** Adds a shift or leave for an advisor of this branch and returns its id. */
fun BranchTx.addShift(advisorId: Long, span: Span, kind: ShiftKind): Long {
    advisorHere(advisorId)
    return writeConn.query(
        "INSERT INTO advisor_shift (advisor_id, period, kind) VALUES (?, tstzrange(?, ?, '[)'), ?) RETURNING id",
        advisorId, span.start, span.end, kind.name,
    ) { it.getLong("id") }.single()
}

/** Removes a shift or leave of an advisor of this branch. */
fun BranchTx.removeShift(advisorId: Long, shiftId: Long) {
    advisorHere(advisorId)
    val rows = writeConn.update("DELETE FROM advisor_shift WHERE id = ? AND advisor_id = ?", shiftId, advisorId)
    if (rows == 0) throw ApiError.notFound("shift")
}

/** Gives an advisor of this branch a skill. Repeating it is fine. */
fun BranchTx.grantSkill(advisorId: Long, skillId: Long) {
    advisorHere(advisorId)
    writeConn.update(
        "INSERT INTO advisor_skill (advisor_id, skill_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
        advisorId, skillId,
    )
}

/** Takes a skill from an advisor of this branch. */
fun BranchTx.revokeSkill(advisorId: Long, skillId: Long) {
    advisorHere(advisorId)
    writeConn.update("DELETE FROM advisor_skill WHERE advisor_id = ? AND skill_id = ?", advisorId, skillId)
}

/** Switches an advisor of this branch on or off. */
fun BranchTx.setActive(advisorId: Long, active: Boolean) {
    advisorHere(advisorId)
    writeConn.update("UPDATE advisor SET active = ? WHERE id = ?", active, advisorId)
}

private fun BranchTx.advisorHere(advisorId: Long) {
    val sql = "SELECT id FROM advisor WHERE id = ? AND branch_id = ?"
    if (conn.query(sql, advisorId, branchId) { it.getLong("id") }.isEmpty()) throw ApiError.notFound("advisor")
}
