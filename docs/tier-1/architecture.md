# Architecture

## Components

```mermaid
flowchart LR
  user["Browser"] -->|"customer.localhost / staff.localhost :8000"| T["Traefik"]
  user -->|"api.localhost"| T
  user -->|"idp.localhost"| T
  T --> WC["web-customer x2 (nginx)"]
  T --> WS["web-staff x2 (nginx)"]
  T -->|"/healthz health check"| A["api1, api2 (Ktor)"]
  T --> IDP["mock-idp (mock-oauth2-server)"]
  A -->|"JWKS fetch"| IDP
  A -->|"JDBC, targetServerType=primary"| PG["pg1, pg2 (Patroni/Spilo)"]
  PG ---|"leader lock"| E["etcd1, etcd2, etcd3"]
  PG -->|"sync replication"| PG
  O["outbox1, outbox2"] -->|"claim, mark sent"| PG
  O -->|"POST /v3/mail/send"| WM["WireMock (SendGrid)"]
  A -.->|"NOTIFY, LISTEN, SSE"| WS
  A -->|"OTLP traces"| TE["Tempo"]
  A -->|"OTLP metrics"| P["Prometheus"]
  A -->|"OTLP logs"| L["Loki"]
  O -->|"OTLP"| P
  P -->|"scrape /metrics"| PG
  P -->|"scrape :8082"| T
  G["Grafana"] --> P
  G --> L
  G --> TE
```

| Component | Service names | Notes |
|---|---|---|
| Traefik v3.3.5 | `traefik` | Docker-label routing on `:8000`; hosts `api.`, `customer.`, `staff.`, `idp.localhost`; CORS middleware (`compose.yaml:157`); API health check `/healthz` every 2 s |
| Docker socket | | Traefik mounts `${DOCKER_SOCK}` (default `/var/run/docker.sock`; `.env` sets rootless `/run/user/1000/docker.sock`). All published ports bind `127.0.0.1` |
| API | `api1`, `api2` | `booking.MainKt`; builds the `CompositionRoot`, runs Flyway at start (`Migrate.kt`; Flyway takes its own lock), serves on 8080 |
| Outbox worker | `outbox1`, `outbox2` | `booking.OutboxMainKt` (`OutboxMain.kt`): `CompositionRoot(AppConfig.load()).booking.listener.run()`; same image and the same env as the API (so `SENDGRID_API_KEY` is required for both), `command:` picks the main class |
| Postgres | `pg1`, `pg2` | `spilo-18` (PostgreSQL 18), `synchronous_mode: true`, `synchronous_mode_strict: false`; `db-init` creates database `booking` |
| DCS | `etcd1..3` | 3-node etcd for Patroni |
| Web | `web-customer-1/2`, `web-staff-1/2` | Static Vue builds served by nginx (`Dockerfile.web`) |
| IdP | `mock-idp` | Two issuers, `customer` and `staff` ([auth.md](auth.md)) |
| Mail | `wiremock` | Answers `POST /v3/mail/send` with 202 (`infra/wiremock/mappings/sendgrid.json`) |
| Observability | `prometheus`, `loki`, `tempo`, `grafana` | [observability.md](observability.md) |

## Code layout

One Gradle build, two projects. `:api-model` holds the plain domain classes the wire shapes come from; the app depends on
it and the `za.skadush.codegen` plugin generates the `<X>Response` classes from them (specs in
`src/codegenSpec/kotlin/booking/specs/Specs.kt`, output in `build/generated/codegen`). The shared library is
`za.skadush.framework` 0.9.0 (`ModulithException`, `RequestContext`, the route verbs, `Access`, `Policy`, `Paginator`).

```
api-model/src/main/kotlin/booking/
  models/                  Advisor, AppointmentType, Assignment, Booking, BookingIds (typed ids), BranchSummary, Closure, Shift, Staff
  UuidSerializer.kt
src/main/kotlin/booking/
  Main.kt                  API entry: config, CompositionRoot, migrate, Netty
  OutboxMain.kt            worker entry: config, CompositionRoot, BookingListener (outbox NOTIFY plus 30 s timer)
  CompositionRoot.kt       PlatformWiring + BookingWiring
  PlatformWiring.kt        pool, clock, token providers, AuthzEngine, EdgeKit (lazy members)
  BookingWiring.kt         every booking class, built once on first read; no DI annotations
  WiringOverrides.kt       what a test replaces (db, clock, the two token providers)
  modules/booking/
    domain/                services, FreeTimes, SlotResults, BookingErrors, AuthorizerBoot
    domain/models/         events, Span, Target, Rules, Hours, ConfirmRequest, Operations, Permissions, ...
    inbound/http/          *Routes.kt (endpoints and their mounts), Policies.kt
    inbound/http/models/   request bodies (init { require }), FreeTimesResponse
    inbound/http/resources/ typed @Resource classes
    inbound/events/        BookingListener (outbox loop)
    outbound/persistence/  repositories, BranchLock, SlotResult
    outbound/persistence/models/   Exposed tables and row classes
    outbound/events/       BookingEventPublisher, BranchNotificationSource
    outbound/mail/         SendGridClient
  platform/infrastructure/
    auth/                  Jwt (installAuth, signedIn), Identity
    config/                AppConfig
    ktor/                  ApiServer (module), OpsRoutes, ErrorGlue, Errors
    persistence/           Db, Migrate, Violation, columns/
```

Dependencies point inward: `inbound` calls `domain`; `domain` calls `outbound` repositories; `platform` never imports
the module. `BoundaryUnitTest` enforces this with Konsist (21 rules, two documented exceptions: `PgRanges` maps the
domain `Span` to a Postgres range, and `ApiServer` mounts the module's routes).

### Codegen

The seven `<X>Response` classes (`Advisor`, `AppointmentType`, `Assignment`, `Booking`, `BranchSummary`, `Closure`,
`Shift`) are generated from `:api-model` and are data classes with the same field names and JSON as the sources.
`spec-baseline/` at the repo root holds one JSON per spec; `checkSpecVersions` compares the specs against it. A change to
a response shape needs `updateSpecBaseline` and a version bump in `Specs.kt` (`version = "1.0.0"` per `classSpec`).

### Classes

| Layer | Class | Does |
|---|---|---|
| domain | `BookingConfirmService` | Confirm under a shared branch lock (`:38`) |
| domain | `BookingChangeService` | Cancel, finish (COMPLETED, NO_SHOW), reschedule |
| domain | `ReassignService` | `reconcile` after a schedule change: move or cancel displaced bookings |
| domain | `ScheduleService`, `AdvisorService` | Opening hours, closures, shifts; advisor skills and active switch; each reconciles |
| domain | `AvailabilityService`, `CalendarService`, `StaffAccessService` | Picker reads, staff calendar, assignment and permission checks |
| domain | `BranchEventsService`, `MailDeliveryService`, `AuthorizerBoot` | SSE source, outbox send, catalogue seed and boot check |
| inbound | `*Routes`, `Policies` | Library verbs on typed resources with an `Access`; `CustomerSignedIn`, `StaffSignedIn`, `CanViewBranch`, `CanChangeBooking`, `CanManageSchedule` |
| inbound | `BookingListener` | Outbox worker: wakes on the `outbox` NOTIFY or every 30 s, claims and sends until drained, prunes hourly |
| outbound | `BranchLock` | The only code that locks a branch row (`BranchLock.kt`, `:49`) |
| outbound | `BookingRepository`, `ScheduleRepository`, `AdvisorRepository`, `AvailabilityRepository`, `CalendarRepository`, `CustomerRepository`, `StaffAccessRepository`, `AuthzRepository`, `OutboxRepository`, `AuditRepository` | All SQL, as extensions on `ReadTx` or `BranchTx` |
| outbound | `BookingEventPublisher` | Outbox row (when the event mails), audit row and `pg_notify`, in the caller's transaction (`BookingEventPublisher.kt`) |
| outbound | `BranchNotificationSource`, `SendGridClient` | The LISTEN connection and its fan-out; the mail HTTP call |

### Wiring

`CompositionRoot(config, overrides)` (`CompositionRoot.kt`) holds `platform: PlatformWiring` and `booking: BookingWiring`.
Every member is a `by lazy` property, so a class is built on first read and no class is constructed outside a wiring
file. `module(root)` (`ApiServer.kt`) installs the edge kit, the `StatusPages` error glue, auth, boots the authorizer and
mounts the routes; `OutboxMain` reads only `booking.listener`. Tests build a root with `WiringOverrides` (test pool, fixed
clock, test token providers).

## Database layer

Queries and writes use the Exposed DSL (`exposed-core`, `exposed-jdbc` 1.6.1, no DAO) over the Hikari pool; tables are
objects in `outbound/persistence/models/*Tables.kt`. Raw SQL stays only where the DSL has no form:

| Raw SQL | Where | Why |
|---|---|---|
| Migrations | Flyway via `Migrate.kt`, `db/migration/*.sql` (two: `V20261126100000__core.sql` holds the whole schema, `V20261126100100__seed.sql` the data) | Flyway applies them in version order and records them in `flyway_schema_history` |
| `EXCLUDE USING gist` constraint | `V20261126100000__core.sql` | The DSL cannot declare it; the code only reacts to SQLSTATE 23P01 |
| LISTEN connection | `BranchNotificationSource.kt` | A dedicated JDBC connection outside the pool; `LISTEN`, `pg_is_in_recovery` and `getNotifications` are driver calls |
| `pg_notify` | `BookingEventPublisher.kt` | NOTIFY has no DSL form; called with channel and payload as parameters |
| Column-type plumbing | `platform/infrastructure/persistence/columns/` (`PgRanges.kt`, `ExposedJavaTime.kt`) | Custom `ColumnType`s for `timestamptz` as `Instant`, `tstzrange` as `Span`, date and time as `java.time` |

## Data placement

All state is in Postgres (database `booking`, schema `src/main/resources/db/migration/`). The API and the worker are
stateless except the `BranchNotificationSource` LISTEN connection and fan-out buffers in each API process (`BranchNotificationSource.kt`).
Tokens live in browser `sessionStorage`. No cache.

| Table | Holds | Guard |
|---|---|---|
| `bank` | booking window days, min lead minutes | CHECKs `> 0`, `>= 0` |
| `branch` | name, IANA time zone | FK to bank |
| `opening_hours` | per branch and ISO weekday 1..7 | PK `(branch_id, day_of_week)`, `close_time > open_time` |
| `closure` | `tstzrange` per branch | finite, non-empty range; gist index |
| `advisor`, `advisor_skill`, `advisor_shift` | advisors, skills, SHIFT/LEAVE ranges | `staff_subject` unique; kind CHECK; finite range |
| `appointment_type`, `skill` | duration 30 or 60 min, required skill | CHECK on duration |
| `customer` | `external_subject` (token `sub`), email | `external_subject` unique; upserted on first confirm |
| `staff_assignment` | staff subject, branch, `valid_from`, `valid_to`, `permission_set` | permission set `staff` or `manager` |
| `booking` | `period`, `local_date`, `status`, `version` | see below |
| `outbox` | one mail per change, `sent_at`, `attempts`, `next_attempt_at` | see below |
| `audit` | who and what per change | FK to booking |
| `authz_permission`, `authz_operation`, `authz_permission_set_grant`, `authz_seed_ledger` | the authorizer catalogue: permissions, declared operations, permission-set grants, seed ledger (`applyOnce`) | seeded once; boot fails if a declared operation has no row |
| `flyway_schema_history` | applied migrations (Flyway's own table) | PK `installed_rank` |

### Constraints that guard bookings (`V20261126100000__core.sql`)

| Constraint | Definition | Guards |
|---|---|---|
| `booking_no_overlap` | `EXCLUDE USING gist (advisor_id WITH =, period WITH &&) WHERE (status <> 'CANCELLED')` | One advisor, one time. Two racing confirms for the same advisor and time: one gets SQLSTATE 23P01. COMPLETED and NO_SHOW keep their time |
| `booking_one_per_day` | `UNIQUE (customer_id, local_date) WHERE status <> 'CANCELLED'` | One live booking per customer per branch-local day; 23505 maps to 409 `one_booking_per_day` (`SlotResults.kt:13`) |
| `outbox (booking_id, event, version)` | `UNIQUE` | One mail row per booking change; version comes from the booking row |
| `booking.version` | optimistic: `UPDATE ... WHERE version = ?` | Stale cancel, reschedule or status change gives 409 `stale_version` (`BookingChangeService.kt`) |

The server picks the advisor: on 23P01 it rolls back to a savepoint and tries the next free advisor
(`BookingRepository.kt`, `SlotResults.kt:8`, used by `BookingConfirmService.kt` and `BookingChangeService.kt`).

### Known limitation: permission keys

The authorizer tables use text natural keys (`authz_permission.id` such as `booking:confirm`), and `authz_operation` and
`authz_permission_set_grant` copy that text. That is fine for a few dozen code-declared rows. It does not scale to a large or
user-defined volume of permissions: the keys and their indexes are wide, a rename cannot cascade (the foreign keys have no
`ON UPDATE CASCADE`), and nothing checks the key format. Backlog row `006-authz-permission-keys-at-volume` covers it
(surrogate keys, or a format `CHECK` plus cascade); revisit if permissions become tenant-defined or numerous.

### Lock order

`Db.inBranchTx` (`BranchLock.kt`) is the only code that locks a branch row; `BranchLock.run` calls it off the
event loop. A `BranchTx` can only be built there, and a schedule write calls `requireExclusive`, so a
write cannot compile into a path without the lock and cannot run under a shared one.

| Step | Lock | Used by |
|---|---|---|
| 1 | `branch` row `FOR UPDATE` (`LockMode.EXCLUSIVE`) | Every branch-rule write: opening hours, closure add/remove, shift/leave add/remove, advisor skill grant/revoke, advisor active, and the `reconcile` that follows |
| 1 | `branch` row `FOR SHARE` (`LockMode.SHARED`) | Confirm, cancel, reschedule, status change (many at once; blocked while a rule write is open) |
| 2 | `customer` row `FOR UPDATE` (after upsert) | Confirm only (`CustomerRepository.kt`, called at `BookingConfirmService.kt`) |
| 2 | `booking` row `FOR UPDATE OF b` | Cancel, reschedule, status (`BookingRepository.kt`, `BookingChangeService.kt`); `reconcile` locks all affected rows `ORDER BY b.id` (`BookingRepository.kt`, `ReassignService.kt`) |
| 3 | inserts: booking, outbox, audit, `pg_notify` | `BookingEventPublisher.publish` (`:14`); NOTIFY is delivered on commit |

Locking rule: lock a whole transaction's branch once, at its entry, and only as much below it as the write needs. The
branch row is the schedule's lock (shared for a booking write, exclusive for a rule write); the customer row serialises
one customer's confirms; a booking row is locked alone (`OF b`), so changes to different bookings do not queue. Reads
(free times, calendar, pickers) take no lock: they show a snapshot and the confirm re-checks under the lock. The outbox
claim uses `SKIP LOCKED`. Only persistence code may lock a row, and only `BranchLock` may use `FOR SHARE`; a Konsist rule
(`invariant-4`) checks both.

Every path takes the branch row first, then customer, then booking rows, so no cycle exists. A booking change reads its
branch id from the booking before locking (`BookingChangeService.kt`). A stale-version client re-reads; the server
never retries.

## Where state lives

| State | Place |
|---|---|
| Bookings, schedule, mail queue, audit | Postgres primary; sync standby replicates |
| Who is primary | etcd (Patroni leader key; `ttl 15`, `loop_wait 5`, `retry_timeout 5`) |
| Event fan-out | In-memory `MutableSharedFlow` per branch, buffer 64, drop oldest (`BranchNotificationSource.kt`) |
| Migration lock | Flyway's own (`pg_advisory_lock` on its history table) |
| Metrics, logs, traces | Prometheus (2 d, 1 GB), Loki (48 h), Tempo (48 h) |
