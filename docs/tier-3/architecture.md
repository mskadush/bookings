# Architecture

Differences from [Tier 1](../tier-1/architecture.md).

## Components

```mermaid
flowchart TB
  B[Browser / oha] --> E["Edge (nginx + njs)"]
  E -->|"tenant = bank-uk"| TUK[traefik-uk]
  E -->|"tenant = bank-de"| TDE[traefik-de]
  E --> IDP["mock-idp: customer, staff, customer-de, staff-de"]
  E --> WEB["Vue customer x2, staff x2"]
  subgraph UK["compose project booking-uk"]
    TUK --> KUK["Ktor x2"]
    KUK --> PUK[("Postgres + sync standby + async standby")]
    KUK --> RUK[("Redis primary + replica, 3 sentinels")]
    OUK["Outbox x2: mail, sweeper, room controller"] --> PUK
    OUK --> RUK
  end
  subgraph DE["compose project booking-de"]
    TDE --> KDE["Ktor x2"]
    KDE --> PDE[("Postgres + sync standby + async standby")]
    KDE --> RDE[("Redis primary + replica, 3 sentinels")]
    OUK2["Outbox x2"] --> PDE
  end
  G["Global Grafana"] -.IDs only.-> UK
  G -.IDs only.-> DE
  D["directory.json: bankId to region"] --- E
  D --- KUK
  D --- KDE
```

| Piece | Tier 3 | Files |
|---|---|---|
| Edge | nginx with an njs script reads the `tenant` (customer) or `bank` (staff) claim and proxies `api.localhost` to `traefik-<region>`. No token: uk (preflight, health). Unknown tenant: 403. Logs method, path, status, region only | `infra/edge/{nginx.conf,edge.js,directory.json}`, `compose.edge.yaml` |
| Bank directory | `bankId` to region, a JSON file shared by the edge and every API. The `bank` table has no `regionId`: the directory is the single source | `infra/edge/directory.json`, `Region.kt` |
| Region stack | Tier 1 compose, parameterised by `REGION`, run as project `booking-<region>`. Web apps and IdP moved to the edge compose; Grafana became global | `compose.yaml`, `infra/regions/*.env` |
| Redis | `redis-1` primary, `redis-2` replica, `sentinel-1..3` (quorum 2, down after 3 s). No persistence: everything in it is a copy or minutes old | `compose.yaml`, `Redis.kt` |
| Cache | Two levels. L1 is Tier 2's Caffeine in each Ktor; L2 is Redis: one hash per branch, field `type:day`, 60 s TTL set once (`NX`). A commit deletes the changed days' Redis fields (the whole hash for a schedule write) and publishes `branch:{id}` with the days; every Ktor evicts those days from its Caffeine on the message | `FreeTimesCache.kt`, `RedisCache.kt`, `RedisEvents.kt` |
| Postgres | Per region a Patroni primary and 2 standbys (`pg1..3`), `synchronous_mode` on, `synchronous_node_count` 1: one sync, one async standby. The JDBC URL lists all three hosts | `compose.yaml` |
| Waiting room | Branch mode OFF, AUTO or ON, schedule windows, Redis queue and counters | `WaitingRoom.kt`, `RoomRunner.kt`, `RoomPolicy.kt`, `RoomStore.kt` |
| HELD | Booking status and `hold_expires_at`; the sweeper cancels expired holds | `Hold.kt`, migration `V20261127100000__tier3.sql` |
| Where call sites changed | `Db.afterCommit`, `BranchTx.sent`, `module(..., tier3)`, `confirmRoute(gate)`, `pickerRoutes(cache)`, `installAuth(tenants)`, `EventSource` | existing files, one-line edits |

## Data placement

Personal data (customer email and subject, bookings, audit, outbox payloads) lives only in the home region's Postgres.
The edge holds the directory (bank IDs and region names) and nothing else. Redis holds branch IDs, customer subjects (as
queue keys, minutes long) and cached free times, in the same region as the API. Global Grafana reads metrics, logs and
traces that carry IDs (the app logs IDs only).

## Constraints with HELD

No constraint changed. `booking_no_overlap` and `booking_one_per_day` already read `WHERE status <> 'CANCELLED'`
(Tier 1 correction 2), so a HELD row blocks the advisor's time and the customer's day exactly like a CONFIRMED one. The
migration only widens the status CHECK, adds `hold_expires_at` with `CHECK ((status = 'HELD') = (hold_expires_at IS NOT NULL))`,
the branch `waiting_room_mode`, and `waiting_room_window`.

## Lock order

Unchanged: branch (`FOR SHARE`), then customer, then rows. A hold, a hold confirm and the sweep all go through
`inBranchTx(..., SHARED)` like a confirm, so a schedule change (EXCLUSIVE) still waits for them.
