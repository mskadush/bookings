package booking

import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/** [RoomStore] in memory, for tests that need no Redis. Windows never roll: counters keep what they were given. */
class MemoryRoomStore : RoomStore {
    private val on = ConcurrentHashMap.newKeySet<Long>()
    private val queues = ConcurrentHashMap<Long, LinkedHashMap<String, Want>>()
    private val tokens = ConcurrentHashMap<Pair<Long, String>, Admission>()
    private val hits = ConcurrentHashMap<Pair<Long, Hit>, Long>()

    private fun queue(branchId: Long) = queues.computeIfAbsent(branchId) { LinkedHashMap() }

    override fun active(branchId: Long) = branchId in on

    override fun setActive(branchId: Long, on: Boolean) {
        if (on) this.on.add(branchId) else this.on.remove(branchId)
    }

    override fun join(branchId: Long, subject: String, want: Want) {
        synchronized(queue(branchId)) { queue(branchId).putIfAbsent(subject, want) }
    }

    override fun position(branchId: Long, subject: String): Long? = synchronized(queue(branchId)) {
        queue(branchId).keys.indexOf(subject).takeIf { it >= 0 }?.let { it + 1L }
    }

    override fun queued(branchId: Long) = synchronized(queue(branchId)) { queue(branchId).size.toLong() }

    override fun head(branchId: Long, limit: Int) = synchronized(queue(branchId)) {
        queue(branchId).entries.take(limit).map { it.key to it.value }
    }

    override fun leave(branchId: Long, subject: String) {
        synchronized(queue(branchId)) { queue(branchId).remove(subject) }
    }

    override fun admit(branchId: Long, subject: String, token: Admission, ttl: Duration) {
        tokens[branchId to subject] = token
    }

    override fun admitted(branchId: Long, subject: String) = tokens[branchId to subject]

    override fun hit(branchId: Long, kind: Hit) {
        hits.merge(branchId to kind, 1L, Long::plus)
    }

    override fun window(branchId: Long) = Counts(
        hits[branchId to Hit.VIEW] ?: 0L,
        hits[branchId to Hit.ATTEMPT] ?: 0L,
        hits[branchId to Hit.CONFLICT] ?: 0L,
    )

    /** Forgets the counters, as the 30-second window does once traffic stops. */
    fun calm(branchId: Long) = Hit.entries.forEach { hits.remove(branchId to it) }
}

/** The Tier 3 wiring over Postgres NOTIFY and an in-process cache: what route tests need beside the room. */
fun testTier3(db: Db, room: WaitingRoom = WaitingRoom(MemoryRoomStore()), tenants: TenantGuard? = null): Tier3 {
    val cache = FreeTimesCache()
    val events = BranchEvents(db.cfg) { id, payload -> if (id == null) cache.clear() else cache.evictFor(id, payload) }
    return Tier3(events, cache, room, tenants)
}
