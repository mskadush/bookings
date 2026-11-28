# Plan 008: Instants only at the boundary

**Created**: 2026-11-28
**Status**: in progress on `experiment/tier-1-finist-time` (base 8caf70b). The branch never lands.

## Alignment

**Goal:** The wire speaks UTC instants only. No LocalDate, LocalTime or zone crosses the API; the client converts to
its own local time. The server keeps `branch.zone` for one thing: one booking per customer per branch day.

## Checklist

- [x] 1 Wire carries UTC Instants only (`...Z`); no LocalDate, LocalTime or zone on any request or response; no client-zone header
- [x] 2 `GET /branches/{branch}/free?type=&from=&to=` replaces `day`; `FreeTimesResponse` is just `starts`
- [x] 3 `GET /staff/branches/{branch}/calendar?from=&to=` replaces `day`
- [x] 4 `BookingResponse` drops `localDate`; api-model spec bumped (Booking 2.0.0) and baselines updated
- [x] 5 Opening hours are dated UTC spans: `PUT /staff/branches/{branch}/opening-hours` takes `[{from,to}]` and replaces
  every span inside the window earliest `from` to latest `to`; body spans must not overlap and need `from < to`;
  table `opening_hours(branch_id, period tstzrange)` with EXCLUDE no-overlap and the bounded CHECK;
  weekday/LocalTime table, Hours, HoursBody, LocalTimeSerializer and pgTime removed; GET of spans in a window added
- [x] 6 Closures dropped (endpoints, table, models, ClosureBody, tests, `scripts/closure-race.sh`); the closure race is
  kept as an opening-hours race
- [x] 7 `branch.zone` kept only for `booking.local_date` (internal); availability reads spans; lead time and window unchanged
- [x] 8 Schema edits in `V20261126100000__core.sql` and `V20261126100100__seed.sql` (dated spans, 09:00 to 17:00 branch-local on weekdays)
- [x] 9 Web customer and staff: from/to from the user's local day, browser-local display, dated-span hours editor, closures UI removed
- [x] 10 Scripts and docs match the new API
- [x] 11 Tests: Stove suites updated; cases for span PUT replacing only its window, overlapping body 400,
  London clock-change day 2026-03-29, one per branch day around local midnight

## Decisions I took (not in the design)

- Free-times window capped at 31 days; `from < to` required (400 otherwise).
- Calendar returns bookings whose period overlaps `[from, to)`.
- The PUT body is validated before authorisation (400 before 403), because the domain may not throw 400.
- Seed block 1 of `authz-seed.conf` is edited in place (closure operations replaced by `schedule.hours.list`), against its append-only comment; the core and seed migrations are also edited in place (Flyway checksums change, so a database must be rebuilt).
- `scripts/closure-race.sh` became `scripts/opening-hours-race.sh`: three PUTs on one day, each opening one more half-hour gap, while confirms flow; it checks no live booking lies outside every opening span.
- Unverified without a build: the framework `restBody` with a `List` body, and that a `Resource` `init` `require` maps to 400.
