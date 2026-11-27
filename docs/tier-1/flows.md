# Flows

One diagram covers confirm, mail and live update; the sections below cover the rest.

```mermaid
sequenceDiagram
  participant C as "Customer app"
  participant A as "API"
  participant D as "Postgres primary"
  participant O as "Outbox worker"
  participant W as "WireMock (SendGrid)"
  participant S as "Staff app (SSE)"
  C->>A: "POST /bookings {branchId, typeId, start}"
  A->>D: "BEGIN, branch FOR SHARE"
  A->>D: "upsert customer, customer FOR UPDATE"
  A->>D: "load day (hours, closures, shifts, bookings)"
  alt "customer already has a live booking that day"
    A-->>C: "201 same booking if same branch, type, start, else 409 one_booking_per_day"
  else "free advisor found"
    A->>D: "INSERT booking (savepoint per advisor)"
    A->>D: "INSERT outbox, audit, pg_notify branch_N"
    A->>D: "COMMIT"
    A-->>C: "201 booking view"
    D-->>A: "NOTIFY branch_N (on commit)"
    A-->>S: "data: {bookingId, event, version}"
    S->>A: "GET /staff/branches/N/calendar (refetch)"
    O->>D: "SELECT unsent FOR UPDATE SKIP LOCKED"
    O->>W: "POST /v3/mail/send"
    W-->>O: "202"
    O->>D: "UPDATE outbox SET sent_at"
  else "no advisor free"
    A->>D: "reload day, compute nearest 5 starts"
    A-->>C: "409 slot_taken + nearby"
  end
```

## Confirm (`Confirm.kt:67`)

- Order: branch `FOR SHARE`, customer upsert and `FOR UPDATE`, load day, then checks (`too_soon`, `too_far`,
  `outside_hours`, `not_on_grid`, `closed`, in that order, `FreeTimes.kt`), insert, outbox, audit, NOTIFY, commit.
- Replay: the customer row lock serialises a customer's requests. If a live booking exists that local day and has the same
  branch, type and start, it is returned with 201 and nothing is written (`Confirm.kt:100`); otherwise 409
  `one_booking_per_day`. Five parallel identical confirms give five 201, one booking, one outbox row (`scripts/retry.sh`).
- 409 `slot_taken`: every free advisor was tried via savepoint and the exclusion constraint refused (23P01), or none was
  free. The day is reloaded (the winner has committed) and the 5 nearest free starts go in `nearby` (`Confirm.kt:90`).

## Cancel and reschedule (`Change.kt`)

- Both take branch `FOR SHARE`, then the booking row `FOR UPDATE`; the branch id is read from the booking first
  (`Change.kt:47`). The client sends the `version` it read; a different version gives 409 `stale_version`, never a retry.
- Cancel sets `CANCELLED` and `version+1`, writes outbox and audit; the time is free at once (constraints exclude
  `CANCELLED`). Reschedule keeps the booking's duration, tries its current advisor first, then others, via the same
  exclusion-constraint savepoint loop; failure gives 409 `slot_taken` with up to 5 nearby starts (`Change.kt:125`).
- Staff cancel is the same function with the staff label; customers get 404 for bookings that are not theirs.

## Closure, auto-cancel, reconcile (`Reassign.kt:17`)

- `POST closures` runs under branch `FOR UPDATE`, inserts the closure, then `reconcile` for CONFIRMED future bookings
  overlapping it; all in one transaction. Shift, leave, skill revoke and advisor deactivate reconcile that advisor's bookings.
- Rule writes reconcile in the same transaction too: opening-hours changes, closure delete and skill grant/revoke
  (the plain writes that used to skip it). A booking outside the new hours or no longer covered is moved to the nearest
  free start that day (`RESCHEDULED`) or cancelled.
- A booking still valid (its advisor free of closure, leave, off-shift) is skipped, so a rerun writes nothing.
  Otherwise: same time with another advisor (`ADVISOR_CHANGED`); else, if a closure covers it, the nearest of 3 free
  starts that day (`RESCHEDULED`); else `CANCELLED`. Each change writes outbox (mail), audit and NOTIFY as `system`.
- `scripts/closure-race.sh` asserts no live booking overlaps a closure afterwards.

## Outbox delivery (`outbox/Outbox.kt`)

- Each cycle claims up to 50 unsent rows due now with `FOR UPDATE OF o SKIP LOCKED`, ordered by id, inside one
  transaction held until every send finished; two workers never take the same row.
- A 2xx marks `sent_at`. A non-2xx or IO error sets `attempts+1` and `next_attempt_at = <app time> + min(2^attempts, 600) s`, computed in the worker from its own clock (`Instant.now()`), not the database.
- Delivery is at least once: a crash after the HTTP call and before commit re-sends, and SendGrid has no idempotency key.
  The loop sleeps 1 s only when idle, survives `SQLException` by retrying, and prunes rows sent over 30 days ago hourly.

## SSE stream (`BranchEvents.kt`)

- One LISTEN connection per API process, opened outside the pool with the same URL; it listens on `branch_<id>` for every
  branch, checks `pg_is_in_recovery()` on each idle poll (1 s) and leaves if the node is no longer primary.
- Each stream is a shared flow per branch (buffer 64, drop oldest). After every (re)connect all streams get
  `{"event":"RESYNC"}`; the staff app refetches the calendar on connect and on every data frame (`web/staff/src/stream.ts`),
  and reconnects after 1 s. NOTIFY is not durable, so the refetch is the recovery.

## Postgres failover

- URL `jdbc:postgresql://pg1:5432,pg2:5432/booking?targetServerType=primary` (`.env`): the driver tries both hosts and
  uses the one that accepts writes. Hikari pool of 10 per process; no proxy.
- Patroni promotes the standby (`synchronous_mode` true, strict false, so the primary keeps writing if the standby dies,
  and `DatabaseWithoutStandby` fires). In-flight requests fail with 5xx; a client retry of confirm is safe (replay).
  The SSE and outbox loops reconnect on their own.
- `scripts/failover.sh` kills `api1`, then the Patroni leader, under ~5 confirms/s, and checks that every 201 seen is in the
  database and that no error preceded the first kill.
