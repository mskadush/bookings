# Flows

Flows are as in [Tier 1](../tier-1/flows.md). Tier 2 adds the cached read and the eviction. The confirm step list
(`Confirm.kt`) ends the same way, and its day reload inside the transaction never reads the cache.

## Cached free-times read

```mermaid
sequenceDiagram
  participant C as "Customer app"
  participant A as "Ktor (either)"
  participant K as "FreeTimesCache"
  participant D as "Postgres"
  C->>A: "GET /branches/N/free?type&day"
  A->>D: "appointment type (1 statement)"
  A->>K: "day(N, skill, day)"
  alt "hit"
    K-->>A: "DayData"
  else "miss or expired"
    A->>D: "branch, hours, closures, advisors, shifts, bookings"
    A->>K: "store"
  end
  A-->>C: "freeStarts(duration, now)"
```

## Evict after the commit, here and in the other Ktor

```mermaid
sequenceDiagram
  participant A as "Ktor 1 (writer)"
  participant D as "Postgres"
  participant B as "Ktor 2"
  A->>D: "BEGIN, branch lock, change, record (outbox, audit, pg_notify)"
  A->>D: "COMMIT (waits for the sync standby)"
  A->>A: "onBranchCommit: evict(branch, days)"
  D-->>A: "NOTIFY branch_N: evict again (harmless)"
  D-->>B: "NOTIFY branch_N: evict(branch, days)"
```

- Which writes: confirm, cancel, reschedule, status change, and every rule write (hours, closure, shift, leave, skill,
  advisor active, and their reconcile). All run through `inBranchTx`, which runs `Db.onBranchCommit` only after a commit; a
  rollback evicts nothing and sends no NOTIFY.
- Rule writes send `{"event":"SCHEDULE"}` in `inBranchTx`; booking writes already send theirs in `record`, and a rule write that displaces bookings also notifies through `reconcile`'s `record`. The hook list is on `Db` (`onBranchCommit`) and runs after Exposed's `transaction` returns, so a rollback (an exception out of the block) runs none.
- The writer evicts itself before its response returns, so a customer's confirm followed by a refetch sees the booking. The
  other Ktor evicts when NOTIFY arrives, typically within milliseconds; the 1-minute TTL covers a lost NOTIFY.
- LISTEN reconnect (Postgres failover): events may have been lost, so the whole cache is cleared, at the point the
  streams get RESYNC (see the SSE section of [Tier 1](../tier-1/flows.md)).
