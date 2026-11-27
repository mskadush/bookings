# Tier 3

Tier 3 is Tier 1 ([../tier-1/README.md](../tier-1/README.md)) plus a global edge, one full stack per country, Redis, and a
waiting room for hot branches. This directory states only what differs; everything not mentioned works as in Tier 1.
The branch started from Tier 1 (`experiment/tier-1-stack`), not from Tier 2, so there is no Caffeine cache to replace:
Redis is the only cache (see Open questions in `by-ai/plans/003-tier-3.md`).

| What changes | Where |
|---|---|
| Edge, directory, regions, Redis, sentinels, compose layout | [architecture.md](architecture.md) |
| Three new routes, one changed route, one changed error | [routes.md](routes.md) |
| Waiting room, hold sweeper, SSE through Redis, cache eviction | [flows.md](flows.md) |
| Tenant claim, home region, per-bank IdP | [auth.md](auth.md) |
| Global Grafana, what the waiting room logs, scripts | [observability.md](observability.md) |

Bring up: `scripts/up.sh` (edge, then `uk` and `de`, each its own compose project). Scenarios: `scripts/all.sh`.

## Known gaps

| # | Plan says | Code does |
|---|---|---|
| 1 | Plan 003 W-items | Nothing was built or run by a person yet: the author had no Gradle, Docker or Redis. Scripts, compose files, nginx and sentinel config are untested |
| 2 | Customer web app signs in to any bank | The web apps log in to the `customer` and `staff` issuers only (bank-uk). German users are tested through `scripts/tokens.sh` (`BANK=bank-de`), not through the UI |
| 3 | Waiting-room UI | None. Customers join and confirm through the three routes in [routes.md](routes.md); the Vue apps are unchanged |
