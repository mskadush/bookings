# Flows

Differences from [Tier 1](../tier-1/flows.md).

## Waiting room: on, queue, admit, confirm

```mermaid
sequenceDiagram
  participant C as Customer
  participant A as API
  participant R as Redis
  participant K as Controller (outbox service, every second)
  participant D as Postgres
  C->>A: GET /branches/1/free
  A->>R: INCR views (10 s buckets)
  K->>R: read views, attempts, 409s, queue
  K->>D: count free times
  Note over K: AUTO: on if views per free time >= 20 and 409 rate >= 50 percent.<br/>Off only if views per time <= 5, 409 rate <= 20 percent and queue empty.
  K->>R: SET wr:1:on (30 s TTL, renewed each tick)
  C->>A: POST /bookings
  A->>R: wr:1:on?
  A-->>C: 429 waiting_room
  C->>A: POST /branches/1/waiting-room
  A->>R: ZADD queue (NX), HSET want
  K->>R: first 50 in the queue
  loop each waiting customer
    K->>D: hold: earliest free time as HELD (branch SHARE, customer FOR UPDATE)
    alt got a time
      K->>R: adm token (TTL = hold), leave queue
    else nothing free
      Note over K: keeps its place
    end
  end
  C->>A: GET /branches/1/waiting-room
  A-->>C: ADMITTED + hold
  C->>A: POST /holds/42/confirm
  A->>D: HELD to CONFIRMED, outbox row, audit
```

Admission is a HELD insert, so the exclusion constraint (not the controller) bounds it: with two workers ticking at
once, or a restart mid-loop, the number of HELD rows still cannot exceed the free times. A customer who already booked
that day fails the one-per-day index and is dropped from the queue. Switching a branch to OFF turns its room off when the
`on` key lapses (at most 30 s); queued customers then book directly.

## Hold expiry

`Db.sweepExpiredHolds` runs every second in each outbox worker: one `UPDATE ... WHERE id IN (... ORDER BY id FOR UPDATE)`
per branch flips HELD rows past `hold_expires_at` to CANCELLED (version + 1, audit `system:hold-sweeper`, no outbox row:
the customer never confirmed). A confirm racing the sweep loses on the row lock and sees `not_held` or `hold_expired`.

## SSE and cache eviction

```mermaid
sequenceDiagram
  participant A as API (writer)
  participant D as Postgres
  participant R as Redis
  participant K as API (every instance)
  participant S as Staff app
  A->>D: COMMIT (booking, outbox, audit)
  A->>R: HDEL the changed days (DEL for a schedule write)
  A->>R: PUBLISH branch:{branch} payload
  R-->>K: pmessage branch:*
  K-->>S: data: payload
  Note over K: each Ktor also evicts its Caffeine entry
```

The publish and the delete happen after the commit, in `Db.afterCommit`, from the payloads `record()` collected. Redis
failure is logged and ignored: the 60 s TTL bounds a stale picker, and every reconnect of the subscription emits a
`RESYNC` so staff apps re-read. The Postgres `pg_notify` call stays in `record()` (harmless) but Tier 3 no longer
LISTENs: eviction (Caffeine and Redis) runs on the Redis message.

## Failover

Redis: a primary that stops answering makes the sentinels promote the replica (`scripts/redis-failover.sh` freezes it with
`docker pause`; `docker stop` would remove its DNS name, so the sentinels could not resolve it and would sit in TILT
without failing over. Sentinels use `resolve-hostnames` and `announce-hostnames`, so names, not static IPs, are enough); the Jedis sentinel pool follows. While it happens
every Redis call fails fast and is treated as a miss (picker, counters) or skipped (publish). The waiting room's `on` key
is lost with an unreplicated write at worst; the controller rewrites it within a second. Postgres failover is as in Tier 1 (the pool gives up on a dead host after 3 s and retries a failed host after 2 s, so a worker is back within seconds of the new leader),
per region, with two standbys: losing one standby keeps writes synchronous (Patroni makes the other standby the sync
one; the async one going changes nothing). Losing the primary promotes the sync standby.
