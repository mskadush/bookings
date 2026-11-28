# Plan 007: Review feedback on the finist architecture

**Created**: 2026-11-28
**Status**: in progress on `experiment/tier-1-finist` (base 7528181, the `TODO: MS` comments). The branch never lands.

## Alignment

**Goal:** Apply the owner's review comments (`grep -rn "TODO: MS" src`) so the code follows the rules behind them:
no rbac vocabulary, messages written at the throw site, one migration tool, paging on every list, the authorizer at
every service entry, endpoints defined once, validated domain models, workers without polling loops.

Wire codes, statuses and paths do not change. Each theme is one commit; each batch is gated before the next starts.

## Checklist

### Batch A
- [x] T10 Flyway (`flyway-core`, `flyway-database-postgresql`) replaces `Migrate.kt` and advisory lock 727274; MigrationsTest reads Flyway's history, file count still derived
- [x] T4 `PermissionSet` value class; `role` becomes permission set in code and schema (`authz_permission_set_grant`, `staff_assignment.permission_set`, seed id `2026-11-27-initial-permission-sets`); `roles` mapped only in `Jwt.kt`; Konsist bans `role`/`roles` elsewhere
- [x] T1 `ModulithException` written in full at each throw site; `conflict`, `notFound`, `refusal`, `BookingErrors` deleted; Konsist: `message =` is a literal used once
- [x] T5 no `internal` modifiers; Konsist: `BranchTx(` and `ReadTx(` constructed only in `BranchLock.kt`
- [x] T12 domain models `@Serializable` with field constraints and `requireValidDomain` in `init`; Konsist rule
- [x] Failover: JDBC URL `connectTimeout=2&socketTimeout=10&hostRecheckSeconds=2`; `scripts/failover.sh` kill-node mode with timestamps and Patroni logs

### Batch B
- [x] T3 paging in the query for the seven list endpoints; keyset batches of 200 in reconcile; Konsist on `List` repository functions
- [x] T2 `access.ensure(ctx, Operations.X, branchId)` at the entry of every public service function; `managed()` and route-level staff policy removed
- [x] T7 `Endpoint<In, Out>` per operation and a generic `RestMount` adapter; paths, statuses and OpenAPI paths unchanged; blank lines between logical steps

### Batch C
- [x] T9 seed moves to `authz-seed.conf` (HOCON) read through `ConfigLoader`
- [x] T6 `pgListen` flow with reconnect, outbox `NOTIFY`, listener as `merge(...).conflate().collect`, `BranchNotificationSource` on `pgListen`
- [x] T11 locking rule and lock order in `architecture.md` and the `BranchLock` KDoc; Konsist on `forUpdate`/`FOR SHARE`
- [x] T8 flow line in each endpoint KDoc; Mermaid sequences in `flows.md`
- [x] KDoc-only: `isSystemCaller`, `lockCustomer`/`insertIgnore`, `ReassignService` writes, `AdvisorService.change` helper, `AdvisorRepository` groupBy comment removed
- [x] Docs: `docs/tier-1` (routes, auth, architecture, observability) and plan 004 Outcome

## Outcome

### Batch B
- One name per operation: the endpoint id is the `Operations` id (`schedule.shifts.create`); the OpenAPI operationId is
  that id in camel case (`scheduleShiftsCreate`). The separate action strings are gone.
- Authorization is one check, in the service, for every public service function (customer ones too). Staff endpoints use
  `ServiceAuthorizes`; customer endpoints keep `CustomerSignedIn` as authentication; `GET /staff/me` keeps `StaffSignedIn`.
- 400 before 403, because the service now decides after the body is read. Affected routes: `PUT` hours, `POST` closures,
  `POST` shifts, `PUT` active, `POST` staff cancel, `POST` staff status.
- A customer token on a staff route is now 403 `forbidden_<permission>` from the service, not `no_staff_role`.
- Each action is registered once: the edge verb registers it in the routing tree, and the endpoints use a registry no
  boot scan reads.

### Batch C
- Seed blocks live in `authz-seed.conf`; the ledger ids are unchanged, so no database reset is needed.
- The outbox now has a `NOTIFY outbox` wake-up (new); retry rows rely on the 30 s timer in `BookingListener`.
- Locking: one rule and one order (branch, customer, booking) in `BranchLock` KDoc and `architecture.md`;
  `AvailabilityService.freeTimes` takes no lock by design. Konsist `invariant-4` keeps row locks in persistence and
  `FOR SHARE` in `BranchLock`; the verb rule now also accepts `serviceChecks`.
- `docs/tier-1` line citations to touched files were reduced to file names; `flows.md` gained cancel and closure sequences.
