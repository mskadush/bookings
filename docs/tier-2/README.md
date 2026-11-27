# Tier 2

Tier 2 is Tier 1 plus one change: a Caffeine cache inside each Ktor for free times (5-minute TTL, evicted on booking and
rule changes), sized for 800 branches, about 1,000 picker views/s and about 4,000 open SSE streams. Everything else is as in
[Tier 1](../tier-1/README.md): same Compose services, schema, routes, auth, confirm transaction and outbox. Plan:
`by-ai/plans/002-tier-2.md`.

| File | What differs from Tier 1 |
|---|---|
| [architecture.md](architecture.md) | The cache, its key and eviction paths, sizing |
| [routes.md](routes.md) | `GET /branches/{id}/free` is served from the cache; no route changes |
| [flows.md](flows.md) | Cached read, evict after commit, remote eviction |
| [auth.md](auth.md) | Nothing; one note on the cache and authorisation |
| [observability.md](observability.md) | Cache counter, `CacheHitRateLow`, `steady-t2.sh` |

Bring-up: `docker compose up -d --build --wait`, then `scripts/seed-t2.sh` (branches 51..800), then `scripts/steady-t2.sh`.
Set `DB_POOL_SIZE` to the Postgres core count.
