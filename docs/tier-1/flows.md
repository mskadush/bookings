# Flows

One diagram covers confirm, mail and live update; the sections below cover the rest.

```mermaid
sequenceDiagram
  participant C as "Customer app"
  participant A as "API (BookingRoutes, BookingConfirmService)"
  participant D as "Postgres primary"
  participant O as "Outbox worker"
  participant W as "WireMock (SendGrid)"
  participant S as "Staff app (SSE)"
  C->>A: "POST /bookings {branchId, typeId, start}"
  A->>D: "BranchLock.run: BEGIN, branch FOR SHARE"
  A->>D: "upsert customer, customer FOR UPDATE"
  A->>D: "load the branch-local day window (opening spans, shifts, bookings)"
  alt "customer already has a live booking that day"
    A-->>C: "201 same booking if same branch, type, start, else 409 one_booking_per_day"
  else "free advisor found"
    A->>D: "BookingRepository: INSERT booking (savepoint per advisor)"
    A->>D: "BookingEventPublisher: INSERT outbox, audit, pg_notify outbox and branch_N"
    A->>D: "COMMIT"
    A-->>C: "201 booking view"
    D-->>A: "NOTIFY branch_N (on commit)"
    A-->>S: "data: {bookingId, event, version}"
    S->>A: "GET /staff/branches/N/calendar (refetch)"
    D-->>O: "NOTIFY outbox (on commit); BookingListener wakes"
    O->>D: "MailDeliveryService: SELECT unsent FOR UPDATE SKIP LOCKED"
    O->>W: "POST /v3/mail/send"
    W-->>O: "202"
    O->>D: "UPDATE outbox SET sent_at"
  else "no advisor free"
    A->>D: "reload day, compute nearest 5 starts"
    A-->>C: "409 slot_taken + nearby (every 409 logged at WARN)"
  end
```

## Confirm (`BookingConfirmService.kt`)

- Order: branch `FOR SHARE`, customer upsert and `FOR UPDATE`, load day, then checks (`too_soon`, `too_far`,
  `outside_hours`, `not_on_grid`, `closed`, in that order, `FreeTimes.kt`; each a 409), insert, outbox, audit, NOTIFY, commit.
- Replay: the customer row lock serialises a customer's requests. If a live booking exists that local day and has the same
  branch, type and start, it is returned with 201 and nothing is written (`BookingConfirmService.kt`, `:69`); otherwise 409
  `one_booking_per_day`. Five parallel identical confirms give five 201, one booking, one outbox row (`scripts/retry.sh`).
- 409 `slot_taken`: every free advisor was tried via savepoint and the exclusion constraint refused (23P01), or none was
  free. The day is reloaded (the winner has committed) and the 5 nearest free starts go in `nearby` (`BookingConfirmService.kt`, `:59`).

## Events (`BookingEventPublisher.kt`)

Every booking change builds one event class (`BookingConfirmedEvent`, `BookingCancelledEvent`, `BookingRescheduledEvent`, `AdvisorChangedEvent`, `BookingFinishedEvent`, all `BookingEvent`) and hands it to `BookingEventPublisher.publish` inside the change's own transaction. The publisher writes the outbox row only when the event asks for mail (a COMPLETED or NO_SHOW change writes none), the audit row, `pg_notify('branch_<id>', {bookingId, branchId, event, version})`, and, for a mail event, `pg_notify('outbox', ...)` to wake the worker. Nothing else writes those three.

## Cancel and reschedule (`BookingChangeService.kt`)

- Both take branch `FOR SHARE`, then the booking row `FOR UPDATE`; the branch id is read from the booking first
  (`BookingChangeService.kt`). The client sends the `version` it read; a different version gives 409 `stale_version`, never a retry.
- Cancel sets `CANCELLED` and `version+1`, writes outbox and audit; the time is free at once (constraints exclude
  `CANCELLED`). Reschedule keeps the booking's duration, tries its current advisor first, then others, via the same
  exclusion-constraint savepoint loop; failure gives 409 `slot_taken` with up to 5 nearby starts (`BookingChangeService.kt`).
- Staff cancel is the same function with the staff label; customers get 409 `booking_not_found` for bookings that are not theirs (`BookingChangeService.kt`).

## Opening-hours change, auto-cancel, reconcile (`ReassignService.kt`)

- `PUT opening-hours` runs under branch `FOR UPDATE`, replaces the spans inside its window, then `reconcile` for CONFIRMED
  future bookings overlapping the window; all in one transaction. Shift, leave, skill revoke and advisor deactivate reconcile that advisor's bookings.
- Rule writes reconcile in the same transaction too: opening-hours changes and skill grant/revoke
  (the plain writes that used to skip it). A booking outside the new spans or no longer covered is moved to the nearest
  free start that day (`RESCHEDULED`) or cancelled.
- A booking still valid (inside one opening span, its advisor free of leave and on shift) is skipped, so a rerun writes nothing.
  Otherwise: same time with another advisor (`ADVISOR_CHANGED`); else, if no opening span covers it, the nearest of 3 free
  starts that day (`RESCHEDULED`); else `CANCELLED`. Each change goes through `BookingEventPublisher.publish` (outbox mail, audit, NOTIFY) as `system`.
- `scripts/opening-hours-race.sh` asserts no live booking lies outside every opening span afterwards.

## Outbox delivery (`MailDeliveryService.kt:27`, `BookingListener.kt`)

- Each cycle claims up to 50 unsent rows due now with `FOR UPDATE OF o SKIP LOCKED`, ordered by id, inside one
  transaction held until every send finished; two workers never take the same row.
- A 2xx marks `sent_at`. A non-2xx or IO error sets `attempts+1` and `next_attempt_at = <app time> + min(2^attempts, 600) s`, computed in the worker from its own clock (`Instant.now()`), not the database.
- Delivery is at least once: a crash after the HTTP call and before commit re-sends, and SendGrid has no idempotency key.
  The listener wakes on the `outbox` NOTIFY and also every 30 s (conflated), so retry rows whose `next_attempt_at`
  has passed are picked up without a notice. It drains until a batch is short, survives `SQLException` by retrying,
  and prunes rows sent over 30 days ago hourly.

## SSE stream (`BranchNotificationSource.kt`, `BranchEventsService.kt`)

- `pgListen` (`PgListen.kt`) is a cold flow of `PgSignal` (`Connected`, `Lost`, `Notice`). Each API process collects one
  LISTEN connection, opened outside the pool with the same URL, on `branch_<id>` for every branch. It checks
  `pg_is_in_recovery()` on each idle poll and leaves if the node is no longer primary; `retryWhen` reconnects with a
  doubling backoff.
- Each stream is a shared flow per branch (buffer 64, drop oldest). After every (re)connect all streams get
  `{"event":"RESYNC"}`; the staff app refetches the calendar on connect and on every data frame (`web/staff/src/stream.ts`),
  and reconnects after 1 s. NOTIFY is not durable, so the refetch is the recovery.

## Cancel as a sequence

```mermaid
sequenceDiagram
  participant C as "Customer app"
  participant A as "API (BookingRoutes, BookingChangeService)"
  participant D as "Postgres primary"
  C->>A: "POST /bookings/{id}/cancel {version}"
  A->>D: "read the booking's branch (no lock)"
  A->>D: "BEGIN, branch FOR SHARE, booking FOR UPDATE"
  alt "version differs or not the owner"
    A-->>C: "409 stale_version or booking_not_found"
  else "current"
    A->>D: "UPDATE status CANCELLED, INSERT outbox, audit, pg_notify"
    A->>D: "COMMIT"
    A-->>C: "200 booking view"
  end
```

## Opening-hours change sequence

```mermaid
sequenceDiagram
  participant M as "Manager app"
  participant A as "API (ScheduleRoutes, ScheduleService, ReassignService)"
  participant D as "Postgres primary"
  M->>A: "PUT /staff/branches/{id}/opening-hours [{from,to}]"
  A->>D: "BEGIN, branch FOR UPDATE (waits for confirms)"
  A->>D: "DELETE spans inside the window, INSERT the new spans"
  loop "batches of 200 CONFIRMED bookings overlapping, FOR UPDATE ORDER BY id"
    A->>D: "move to another advisor, nearest start, or cancel"
    A->>D: "INSERT outbox, audit, pg_notify per change"
  end
  A->>D: "COMMIT"
  A-->>M: "204"
```

## Postgres failover

- URL `jdbc:postgresql://pg1:5432,pg2:5432/booking?targetServerType=primary&connectTimeout=2&socketTimeout=5&hostRecheckSeconds=2`
  (`.env`): the driver tries both hosts and uses the one that accepts writes. Hikari pool of 10 per process
  (`db.connection-timeout-ms` 3000 in `application.conf`); no proxy.
- Patroni promotes the standby (`synchronous_mode` true, strict false, so the primary keeps writing if the standby dies,
  and `DatabaseWithoutStandby` fires). Promotion takes about `ttl` (15 s) plus a loop (5 s) after the leader dies.
  With no primary, a request waits at most the Hikari connection timeout (3 s) and answers 500 `database_unavailable`
  ("We couldn't save that just now. Please try again."), mapped once in `Db.tx` (`Unavailable.kt`); never 502/503/504.
  A statement or commit already in flight on a dead node holds up to `socketTimeout` (5 s, below the 10 s client
  timeout). That also happens when the sync standby dies: commits wait for it until Patroni drops it from
  `synchronous_standby_names` (about one loop after the kill; the Patroni log shows "Updating synchronous privilege ...
  to []"), and one cut off at 5 s answers 500 `database_unavailable`. A commit cut off this way may still be durable, so
  the client can see a 500 for a booking that exists. That is not a lost booking: the lost-booking check covers only
  the 201s. A client retry of confirm is safe (replay). The SSE loop and the outbox LISTEN connection reconnect on their own (`pgListen` backs off and retries); a mail cycle that fails with a SQL error or `database_unavailable` is logged and retried on the next wake-up, any other error ends the worker, and compose restarts it (`restart: on-failure`).
- Edge (Traefik, `compose.yaml`): forwarding dial timeout 1 s and response-header timeout 8 s (above the app's worst
  case of `socketTimeout` 5 s, below the 10 s client limit); the api service health check `/healthz` every 1 s takes a
  dead api out of the pool; a `retry` middleware (2 attempts) sends a request whose dial to a vanished api failed to the
  other one. Traefik v3.3.5 (`pkg/middlewares/retry/retry.go`) turns retry off for a request as soon as its headers or
  body are written to a backend (`WroteHeaders`, `WroteRequest`), so a confirm that reached an app is never replayed.
- `scripts/failover.sh` kills `api1`, then a Patroni node (`KILL_ROLE=leader|replica`, or `KILL_NODE=pg1|pg2`), under ~5
  confirms/s with a 10 s client timeout. It reports from end times (seconds from the kill to the first 201 completing
  after it, the longest request, counts of `database_unavailable` 500s, other 5xx and timeouts) and passes only if no
  booking is lost, no request times out, every confirmed booking gets its email within `MAIL_WAIT` (`scripts/local.env`), and every non-201 is the api1 kill's 502/504, the one in-flight 500 or a
  `database_unavailable` 500. Kill time and the Patroni "promoted" lines go to the run's work directory.
