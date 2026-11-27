package booking

private const val DEFAULT_ON_VIEWS = 20.0
private const val DEFAULT_OFF_VIEWS = 5.0
private const val DEFAULT_ON_CONFLICTS = 0.5
private const val DEFAULT_OFF_CONFLICTS = 0.2

/** What a branch saw in the last window, and how many are waiting. */
data class Pressure(val views: Long, val attempts: Long, val conflicts: Long, val freeSlots: Long, val queued: Long)

/**
 * When a branch's waiting room turns on and off by itself.
 *
 * On needs both signals hot: picker views per free slot at or above [onViewsPerSlot] and the share of confirm attempts
 * that got 409 at or above [onConflictRate]. Off needs both calm and nobody waiting. Between the two sets of numbers
 * the state does not change, so a branch hovering near a line does not flap, and a queue is never dropped.
 */
data class Thresholds(
    val onViewsPerSlot: Double = DEFAULT_ON_VIEWS,
    val offViewsPerSlot: Double = DEFAULT_OFF_VIEWS,
    val onConflictRate: Double = DEFAULT_ON_CONFLICTS,
    val offConflictRate: Double = DEFAULT_OFF_CONFLICTS,
) {
    init {
        require(offViewsPerSlot < onViewsPerSlot) { "off views must be below on views" }
        require(offConflictRate < onConflictRate) { "off conflict rate must be below on conflict rate" }
    }

    /** The next state, given the current one. */
    fun next(on: Boolean, p: Pressure): Boolean {
        val viewsPerSlot = p.views.toDouble() / maxOf(p.freeSlots, 1)
        val conflictRate = if (p.attempts == 0L) 0.0 else p.conflicts.toDouble() / p.attempts
        return if (on) {
            !(viewsPerSlot <= offViewsPerSlot && conflictRate <= offConflictRate && p.queued == 0L)
        } else {
            viewsPerSlot >= onViewsPerSlot && conflictRate >= onConflictRate
        }
    }

    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()) = Thresholds(
            env["ROOM_ON_VIEWS_PER_SLOT"]?.toDouble() ?: DEFAULT_ON_VIEWS,
            env["ROOM_OFF_VIEWS_PER_SLOT"]?.toDouble() ?: DEFAULT_OFF_VIEWS,
            env["ROOM_ON_CONFLICT_RATE"]?.toDouble() ?: DEFAULT_ON_CONFLICTS,
            env["ROOM_OFF_CONFLICT_RATE"]?.toDouble() ?: DEFAULT_OFF_CONFLICTS,
        )
    }
}
