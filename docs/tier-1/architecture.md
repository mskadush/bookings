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
| Traefik v3.3.5 | `traefik` | Docker-label routing on `:8000`; hosts `api.`, `customer.`, `staff.`, `idp.localhost`; CORS middleware (`compose.yaml:158`); API health check `/healthz` every 2 s |
| Docker socket | | Traefik mounts `${DOCKER_SOCK}` (default `/var/run/docker.sock`; `.env` sets rootless `/run/user/1000/docker.sock`). All published ports bind `127.0.0.1` |
| API | `api1`, `api2` | `booking.MainKt`; migrates at start (advisory lock `Migrate.kt:43`), serves on 8080 |
| Outbox worker | `outbox1`, `outbox2` | `booking.outbox.OutboxMainKt`; same image as API, `command:` picks the main class |
| Postgres | `pg1`, `pg2` | `spilo-17`, `synchronous_mode: true`, `synchronous_mode_strict: false`; `db-init` creates database `booking` |
| DCS | `etcd1..3` | 3-node etcd for Patroni |
| Web | `web-customer-1/2`, `web-staff-1/2` | Static Vue builds served by nginx (`Dockerfile.web`) |
| IdP | `mock-idp` | Two issuers, `customer` and `staff` ([auth.md](auth.md)) |
| Mail | `wiremock` | Answers `POST /v3/mail/send` with 202 (`infra/wiremock/mappings/sendgrid.json`) |
| Observability | `prometheus`, `loki`, `tempo`, `grafana` | [observability.md](observability.md) |

## Database layer

Queries and writes use the Exposed DSL (`exposed-core`, `exposed-jdbc` 1.6.1, no DAO) over the Hikari pool; tables are
objects in `Tables.kt`. Raw SQL stays only where the DSL has no form:

| Raw SQL | Where | Why |
|---|---|---|
| Migrations | `Migrate.kt`, `db/migration/*.sql` | Schema, seed, advisory lock and `schema_migration` bookkeeping run as plain statements |
| `EXCLUDE USING gist` constraint | `V20261126100000__core.sql` | The DSL cannot declare it; the code only reacts to SQLSTATE 23P01 |
| LISTEN connection | `BranchEvents.kt` | A dedicated JDBC connection outside the pool; `LISTEN`, `pg_is_in_recovery` and `getNotifications` are driver calls |
| `pg_notify` | `BranchLock.kt` | NOTIFY has no DSL form; called with channel and payload as parameters |
| Column-type plumbing | `Tables.kt` | Custom `ColumnType`s for `timestamptz` as `Instant`, `tstzrange` as `Span`, date and time as `java.time` |

## Data placement

All state is in Postgres (database `booking`, schema `src/main/resources/db/migration/`). The API and the worker are
stateless except the `BranchEvents` LISTEN connection and fan-out buffers in each API process (`BranchEvents.kt:30`).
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
| `staff_assignment` | staff subject, branch, `valid_from`, `valid_to`, role | role in `staff`, `manager` |
| `booking` | `period`, `local_date`, `status`, `version` | see below |
| `outbox` | one mail per change, `sent_at`, `attempts`, `next_attempt_at` | see below |
| `audit` | who and what per change | FK to booking |
| `schema_migration` | applied migration names | PK `version` |

### Constraints that guard bookings (`V20261126100000__core.sql`)

| Constraint | Definition | Guards |
|---|---|---|
| `booking_no_overlap` | `EXCLUDE USING gist (advisor_id WITH =, period WITH &&) WHERE (status <> 'CANCELLED')` | One advisor, one time. Two racing confirms for the same advisor and time: one gets SQLSTATE 23P01. COMPLETED and NO_SHOW keep their time |
| `booking_one_per_day` | `UNIQUE (customer_id, local_date) WHERE status <> 'CANCELLED'` | One live booking per customer per branch-local day; 23505 maps to 409 `one_booking_per_day` (`Confirm.kt:117`) |
| `outbox (booking_id, event, version)` | `UNIQUE` | One mail row per booking change; version comes from the booking row |
| `booking.version` | optimistic: `UPDATE ... WHERE version = ?` | Stale cancel, reschedule or status change gives 409 `stale_version` (`Change.kt:69`) |

The server picks the advisor: on 23P01 it rolls back to a savepoint and tries the next free advisor
(`Confirm.kt:117`, `Change.kt:84`).

### Lock order

`inBranchTx` (`BranchLock.kt:28`) is the only code that locks a branch row. `BranchTx.writeConn` refuses a shared lock
(`BranchLock.kt:23`), so a schedule write cannot compile into a path without `FOR UPDATE`.

| Step | Lock | Used by |
|---|---|---|
| 1 | `branch` row `FOR UPDATE` (`LockMode.EXCLUSIVE`) | Every branch-rule write: opening hours, closure add/remove, shift/leave add/remove, advisor skill grant/revoke, advisor active, and the `reconcile` that follows |
| 1 | `branch` row `FOR SHARE` (`LockMode.SHARED`) | Confirm, cancel, reschedule, status change (many at once; blocked while a rule write is open) |
| 2 | `customer` row `FOR UPDATE` (after upsert) | Confirm only (`Confirm.kt:107`) |
| 2 | `booking` row `FOR UPDATE OF b` | Cancel, reschedule, status (`Change.kt:54`); `reconcile` locks all affected rows `ORDER BY b.id` (`Reassign.kt:17`) |
| 3 | inserts: booking, outbox, audit, `pg_notify` | `record` (`BranchLock.kt:35`); NOTIFY is delivered on commit |

Every path takes the branch row first, then customer, then booking rows, so no cycle exists. A stale-version client
re-reads; the server never retries.

## Where state lives

| State | Place |
|---|---|
| Bookings, schedule, mail queue, audit | Postgres primary; sync standby replicates |
| Who is primary | etcd (Patroni leader key; `ttl 15`, `loop_wait 5`, `retry_timeout 5`) |
| Event fan-out | In-memory `MutableSharedFlow` per branch, buffer 64, drop oldest (`BranchEvents.kt:30`) |
| Migration lock | Postgres advisory lock `727274` |
| Metrics, logs, traces | Prometheus (2 d, 1 GB), Loki (48 h), Tempo (48 h) |
