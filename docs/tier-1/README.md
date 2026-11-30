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
| 5 | W10: outbox wake-up by NOTIFY with polling backstop | Deliberate: polling only, 1 s sleep when idle (`OutboxMain.kt`). Polling every second is enough at this load, so no NOTIFY path |
| 7 | W9: `infra/patroni/*` | No `infra/patroni/`; Patroni is configured by env in `compose.yaml:14`. `scripts/smoke.sh` checks a leader and a sync standby through the Patroni REST `/cluster` |
