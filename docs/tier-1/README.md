# Tier 1

Tier 1 is the single-region baseline of the branch booking system: one bank, 50 seeded branches, a Ktor API (x2) and an
outbox mail worker (x2) on one Postgres cluster (Patroni with a synchronous standby, three etcd nodes), two Vue front ends
(customer, staff), a mock OIDC IdP, WireMock standing in for SendGrid, and Prometheus, Loki, Tempo and Grafana. There is no
cache. Correctness rests on Postgres constraints and one branch-row lock. The whole stack comes up with
`docker compose up -d --build --wait` (`compose.yaml:1`); `scripts/` holds the load and failure scenarios.

| File | Content |
|---|---|
| [architecture.md](architecture.md) | Components, data placement, constraints, lock order |
| [routes.md](routes.md) | Every HTTP route with auth, request, response, errors |
| [flows.md](flows.md) | Confirm, cancel/reschedule, closure, outbox, SSE, failover |
| [auth.md](auth.md) | JWT providers, staff assignment, PKCE login, mock IdP |
| [observability.md](observability.md) | OTel signals, Grafana, alerts, load scripts |

## Known gaps

Where the code differs from `by-ai/plans/001-tier-1.md`. The docs describe the code.

| # | Plan says | Code does |
|---|---|---|
| 1 | W4: `GET /branches/{id}/free?skill=&day=` | `?type=<appointment type id>&day=` (`Availability.kt:122`) |
| 2 | W6/W3: displacement runs "after the closure commit" | `reconcile` runs inside the same exclusive transaction as the closure or shift write (`ScheduleRoutes.kt:52`) |
| 3 | W3: all schedule writes reconcile as needed | `PUT opening-hours`, `DELETE closure` and `PUT skills` do not reconcile; bookings outside new hours stay `CONFIRMED` |
| 4 | W6: reassign job called after commits | `Db.reassignAdvisor` (`Reassign.kt:55`) exists but no route or worker calls it |
| 5 | W10: outbox wake-up by NOTIFY with polling backstop | Polling only, 1 s sleep when idle (`OutboxMain.kt`); no NOTIFY listener in the worker |
| 6 | W7: audience-scoped tokens | The mock IdP puts `aud: ["booking"]` in tokens, but the verifier checks signature and issuer only (`Auth.kt:22`); `aud` is not checked |
| 7 | W9: `infra/patroni/*`; smoke shows `patronictl list` with a sync standby | No `infra/patroni/`; Patroni is configured by env in `compose.yaml:14`. `scripts/smoke.sh` checks container health, one 201, one mail and a Tempo trace, not `patronictl` |
| 8 | W11: smoke shows a log line in Loki; Grafana provisioned from files | `smoke.sh` checks Tempo only; Grafana provisioning holds datasources only, no dashboards (`infra/grafana/provisioning/datasources/ds.yaml`) |
| 9 | W13: staff front end has closures and leave | The staff app has calendar, cancel, complete/no-show and live refresh only (`web/staff/src/api.ts`); closures and shifts are API-only |
| 10 | W14: `scripts/token.sh` | The file is `scripts/tokens.sh` |
| 11 | W9: CORS for browser calls | Traefik CORS allows `GET,POST,OPTIONS` only (`compose.yaml:160`); the PUT and DELETE schedule routes would fail a browser preflight (no web app calls them) |
| 12 | W5: reasons in 422 and 409 | Matches, plus 400 for malformed input; body parse errors are not mapped by `StatusPages` (`App.kt:39`) |
| 13 | Staff "today" is one rule | `staffFor` uses the branch-local date (`StaffAccess.kt:40`); `GET /staff/me` uses the UTC date (`StaffAccess.kt:55`). Near midnight the two can differ |
