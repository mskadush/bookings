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

The Tier 1 statement "no custom metrics" no longer holds. The Prometheus name is to be confirmed against the first run,
like `PoolWaitHigh`. Pool wait stays on the agent's Hikari metric. There is no Alertmanager.

## Alert (`infra/prometheus/alerts.yml`)

| Alert | Expression | For | Meaning |
|---|---|---|---|
| `CacheHitRateLow` | `sum(rate(booking_cache_requests_total{result="hit"}[5m])) / sum(rate(booking_cache_requests_total[5m])) < 0.8` | 5 m | Hit rate below the T2 target of 80% |

## Load scripts

| Script | Load (oha) | Pass criteria | Watch while it runs |
|---|---|---|---|
| `seed-t2.sh` | none | 800 branches exist (adds 51..800; safe to repeat) | |
| `steady-t2.sh` | Reads: `oha -z DUR -q 1000 -c 200 --urls-from-file` over 800 branches x 3 types x 3 days (7,200 URLs, `DUR` default 120 s); confirms 50/s over 800 branches | Read p99 < 200 ms, no read errors, every confirm 201, hit rate > 0.8 and pool wait p99 < 100 ms (both queried from Prometheus after the run) | `CacheHitRateLow`, `PoolWaitHigh`, API CPU, Postgres CPU |
| `all.sh` | seeds, then `steady`, `steady-t2`, `storm`, `retry`, `closure-race`, `failover` | Every Tier 1 test still passes on the 800-branch data | |

The run needs 120 s because the first minute fills the 7,200 hot keys: each key misses at most once per TTL, so the hit
rate approaches 1 - (misses / views) = about 88% over two minutes and cannot reach 80% in 30 s. `steady-t2.sh` needs `oha`
with `--urls-from-file`, `psql`, and Prometheus on `:9090`.
