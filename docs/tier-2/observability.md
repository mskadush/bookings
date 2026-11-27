# Observability

Signal path, Grafana and the other alerts are as in [Tier 1](../tier-1/observability.md). Tier 2 adds one metric, one alert
and one load script.

## Cache metric

`FreeTimesCache.observe` registers an observable counter through the OpenTelemetry API (`opentelemetry-api` 1.45.0, the
version bundled in agent 2.11.0; the agent supplies the SDK, so the app sets no exporter). It reaches Prometheus on the
existing OTLP push every 10 s.

| OTel instrument | Prometheus series | Labels |
|---|---|---|
| `booking.cache.requests` | `booking_cache_requests_total` | `result` = `hit` or `miss` |
| `booking.db.pool.wait_ms` (histogram, ms) | `booking_db_pool_wait_ms_bucket` | none |

Pool wait comes from `PoolWaitMetrics`, a Hikari `MetricsTrackerFactory`; the agent's own Hikari metric never reached Prometheus.

The Tier 1 statement "no custom metrics" no longer holds. There is no Alertmanager.

## Alert (`infra/prometheus/alerts.yml`)

| Alert | Expression | For | Meaning |
|---|---|---|---|
| `PoolWaitHigh` | `histogram_quantile(0.99, sum by (le) (rate(booking_db_pool_wait_ms_bucket[1m]))) > 100` | 1 m | Pool p99 wait above 100 ms |
| `CacheHitRateLow` | `sum(rate(booking_cache_requests_total{result="hit"}[5m])) / sum(rate(booking_cache_requests_total[5m])) < 0.8` | 5 m | Hit rate below the T2 target of 80% |

## Load scripts

| Script | Load (oha) | Pass criteria | Watch while it runs |
|---|---|---|---|
| `seed-t2.sh` | none | 800 branches exist (adds 51..800; safe to repeat) | |
| `steady-t2.sh` | Reads: `oha -z DUR -q 1000 -c 200 --urls-from-file` over 800 branches x 3 types x 3 days (7,200 URLs, `DUR` default 120 s); confirms 50/s from 6,000 distinct customers over 800 branches, each confirm's status and error code recorded; one warm-up pass over the 7,200 URLs first | Read p99 < 200 ms, no read errors, every confirm 201, hit rate > 0.8 and pool wait p99 < 100 ms (both queried from Prometheus after the run) | `CacheHitRateLow`, `PoolWaitHigh`, API CPU, Postgres CPU |
| `all.sh` | seeds, then `steady`, `steady-t2`, `storm`, `retry`, `closure-race`, `failover` | Every Tier 1 test still passes on the 800-branch data | |

The warm-up pass is explicit: a cold cache plus cold pool after the seed gave a p99 of 255 ms against 9.8 ms warm, a stampede of first reads, not a steady-state cost. The pool is 20 connections (`DB_POOL_SIZE` in `.env`). The script fails when Prometheus has no cache or pool-wait data, and reads oha's p99 in ms or sec. The seed must run on a fresh database: `seed-t2.sh` fails when a branch has no advisor for a skill.

What the hit rate means. After the warm-up nothing expires within the 120 s run (TTL 5 min), so the measured rate counts only
eviction misses and is above steady state. The script therefore prints the measured rate and a steady-state estimate that
subtracts the TTL term, `PODS x 7,200 / TTL seconds` misses/s per 1,000 views/s (default 2 pods, 300 s: 0.048), and gates
on the estimate. Running a full TTL cycle would take 5+ minutes; the estimate is the honest shortcut. `steady-t2.sh` needs `oha`
with `--urls-from-file`, `psql`, and Prometheus on `:9090`.
