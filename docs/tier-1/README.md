# Tier 1

Tier 1 is the single-region baseline of the branch booking system: one bank, 50 seeded branches, a Ktor API (x2) and an
outbox mail worker (x2) on one Postgres cluster (Patroni with a synchronous standby, three etcd nodes), two Vue front ends
(customer, staff), a mock OIDC IdP, WireMock standing in for SendGrid, and Prometheus, Loki, Tempo and Grafana. There is no
cache. Correctness rests on Postgres constraints and one branch-row lock. The whole stack comes up with
`docker compose up -d --build --wait` (`compose.yaml:1`; the image build reads GitHub Packages credentials, `gh.user` and `gh.token`, from `~/.gradle/gradle.properties` as a build secret; only those two keys are read, and the image is built and run on JDK 25 because the framework library is Java 25 bytecode); `scripts/` holds the load and failure scenarios.

| File | Content |
|---|---|
| [architecture.md](architecture.md) | Components, code layout, wiring, codegen, data placement, constraints, lock order |
| [routes.md](routes.md) | Every HTTP route with auth, request, response, errors |
| [flows.md](flows.md) | Confirm, cancel/reschedule, opening-hours change, outbox, SSE, failover |
| [auth.md](auth.md) | JWT providers, staff assignment, PKCE login, mock IdP |
| [observability.md](observability.md) | OTel signals, Grafana, alerts, load scripts |

## Known gaps

Where the code differs from `by-ai/plans/001-tier-1.md`, or leaves something out on purpose (plan 004). The docs describe the code.

| # | Plan says | Code does |
|---|---|---|
| 5 | W10: outbox wake-up by NOTIFY with polling backstop | Done: the publisher sends `NOTIFY outbox` for a mail event and `BookingListener` wakes on it (`pgListen`); a 30 s timer is the backstop for retry rows |
| 7 | W9: `infra/patroni/*` | No `infra/patroni/`; Patroni is configured by env in `compose.yaml:14`. `scripts/smoke.sh` checks a leader and a sync standby through the Patroni REST `/cluster` |
| 8 | JUnit 5 + kotlin-test against a Postgres named by `TEST_DB_URL` | `BookingIntegrationTest` and `BookingUnitTest` on TestBalloon and Stove (Postgres 18 in a container, WireMock for SendGrid). The routes, auth and SSE suites stay on `testApplication` and embedded servers: they need per-suite token providers and fake JWKS servers that Stove's single app does not offer |
| 9 | Paging in the database | Collections are read whole and paged in memory (`Paging.kt`); at 50 branches the lists are small |
| 10 | A generated API client for the web apps | The Vue apps keep their hand-written clients; `GET /openapi.json` exists for a later one |
| 11 | Retention of personal data (`customer.email`, outbox payload, `audit.who`) | Kept as is; a later cleanup is decided in plan 004 Q8 |
