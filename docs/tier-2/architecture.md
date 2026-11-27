# Architecture

Same components as [Tier 1](../tier-1/architecture.md#components); no service is added. Inside each API process:

```mermaid
flowchart LR
  R["GET /branches/{id}/free"] --> FC["FreeTimesCache (Caffeine)"]
  FC -->|"miss: loadDay, 5 statements"| PG[("Postgres primary")]
  W["inBranchTx commit"] -->|"Db.onBranchCommit: evict(branch, days)"| FC
  W -->|"pg_notify branch_N"| PG
  PG -->|"NOTIFY on commit"| BE["BranchEvents LISTEN (this and the other Ktor)"]
  BE -->|"onChange(branch, payload): evict days; reconnect: clear"| FC
```

## The cache (`FreeTimesCache.kt`)

| | |
|---|---|
| Key | (branch, skill, day), as one Caffeine entry per branch holding a map of (skill, day) |
| Value | `DayData`: opening hours, closures, advisors with shifts, leave and bookings (the inputs of free time). The start list is computed per request, so the 30 and 60 minute types of a skill share an entry |
| TTL | 1 minute after the branch's first entry (`expireAfterWrite`); entries of a branch die together |
| Size | Up to 1,000 branch entries (800 at Tier 2). Hot set about 7,200 keys (800 branches x 3 skills x 3 days) |
| Eviction | A whole branch at a time: after a local commit, on any NOTIFY of that branch, and everything on a LISTEN reconnect |
| Not cached | Confirm and reschedule (they re-read inside the transaction), the appointment type lookup, branch lists, calendar |

A stale entry is safe: the confirm transaction re-checks, so the worst case is 409 `slot_taken`, never a double booking
(spec, "Availability and caching"). A reader that loaded before a commit can still store its pre-commit data after the
eviction; the 1-minute TTL bounds that.

**Hit rate expected.** Each Ktor has its own cache. With two pods the misses are TTL misses (7,200 keys x 2 / 60 s = 240/s)
plus per-day eviction misses (50 confirms/s x 2 pods = 100/s): about 340 per 1,000 views, about 66% hits; 67.4% was
measured. The target is therefore > 60%, not 80%.

Eviction is per (branch, day): a booking write names its days in the NOTIFY payload (`days`; a reschedule names two) and
only those days leave the branch's entry. Rule writes, a payload without days and a LISTEN reconnect evict the whole branch
or cache. Whole-branch eviction gave a 55% hit rate at 50 confirms/s.

## Differences in the data path

| | Tier 1 | Tier 2 |
|---|---|---|
| Data placement | "No cache" | Cache is an in-process copy; Postgres stays the only source of truth, the cache can be lost and rebuilt |
| Lock order | as Tier 1 | unchanged; eviction runs after the commit, outside the locks |
| NOTIFY | `record` (booking changes) | + one `SCHEDULE` NOTIFY from `inBranchTx` in `EXCLUSIVE` mode (every rule write, sent with `exec("SELECT pg_notify(?, ?)")` like `record`), so the other Ktor evicts even when nothing is displaced |
| Pool | `DB_POOL_SIZE` 10 | env, set to the Postgres core count |
| Seed | 50 branches | 800 (`infra/seed/tier2.sql`, not a migration, so Tier 1 tests keep their 50-branch seed) |
