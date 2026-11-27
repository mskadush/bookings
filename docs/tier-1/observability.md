# Observability

## Signal path

```mermaid
flowchart LR
  JVM["API and outbox JVMs + OTel Java agent 2.11.0"] -->|"OTLP http/protobuf traces"| T["Tempo :4318"]
  JVM -->|"OTLP metrics, every 10 s"| P["Prometheus OTLP receiver"]
  JVM -->|"OTLP logs"| L["Loki /otlp"]
  PG["Patroni :8008/metrics"] -->|"scrape"| P
  TR["Traefik :8082"] -->|"scrape"| P
  P --> AL["alerts.yml"]
  G["Grafana :3000"] --> P
  G --> L
  G --> T
```

The agent is attached in `Dockerfile` (`JAVA_TOOL_OPTIONS=-javaagent:/otel/agent.jar`). Endpoints and intervals are env in
`compose.yaml:39`. `OTEL_SERVICE_NAME` is `booking-api` for `api1/2` and `booking-outbox` for `outbox1/2`. The app has no
metrics library and no custom metrics; everything comes from the agent's instrumentation.

| Signal | Source | Sink | Config |
|---|---|---|---|
| Traces | OTel agent (HTTP server, JDBC, HttpClient) | Tempo OTLP/HTTP `tempo:4318/v1/traces` | `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT`; `infra/tempo/tempo.yaml`, 48 h retention |
| App metrics | OTel agent (JVM, HTTP, Hikari) | Prometheus `/api/v1/otlp/v1/metrics`, `--web.enable-otlp-receiver`, push every 10 s | `OTEL_METRIC_EXPORT_INTERVAL=10000` |
| Logs | OTel agent log appender | Loki `loki:3100/otlp/v1/logs` | `OTEL_LOGS_EXPORTER=otlp`; `infra/loki/loki.yaml`, 48 h retention |
| Postgres metrics | Patroni REST `/metrics` on `pg1:8008`, `pg2:8008` | Prometheus scrape, 10 s | `infra/prometheus/prometheus.yml` |
| Proxy metrics | Traefik `metrics` entrypoint `:8082` | Prometheus scrape | `compose.yaml:55` |

Prometheus keeps 2 days or 1 GB. Compose maps Prometheus `9090`, Tempo `3200`, Grafana `3000`, WireMock `8089`.

## Grafana (`infra/grafana/provisioning/datasources/ds.yaml`)

Anonymous access as Admin (`compose.yaml:285`). Provisioned datasources only; there are no dashboards.

| Datasource | uid | URL | Notes |
|---|---|---|---|
| Prometheus | `prometheus` | `http://prometheus:9090` | default |
| Loki | `loki` | `http://loki:3100` | |
| Tempo | `tempo` | `http://tempo:3200` | `tracesToLogsV2` points at Loki |

## Alert rules (`infra/prometheus/alerts.yml`)

| Alert | Expression | For | Meaning |
|---|---|---|---|
| `DatabaseWithoutStandby` | `sum(patroni_sync_standby) < 1` | 30 s | No synchronous standby: the primary is acknowledging writes without a replica copy |
| `PoolWaitHigh` | `histogram_quantile(0.99, sum by (le) (rate(db_client_connection_wait_time_seconds_bucket[1m]))) > 0.1` | 1 m | p99 wait for a pooled connection above 100 ms. The file notes the metric name is to be confirmed against a first run |

No Alertmanager is configured; alerts are visible in the Prometheus UI only. Outbox age, 409 rate and SSE stream count are
not instrumented (comment in `alerts.yml`).

Outbox retries back off by `min(2^attempts, 600)` seconds, computed from the worker's own clock; a stuck mail shows as
rising `attempts` and a later `next_attempt_at` on its `outbox` row, not as a metric.

## Load scripts (`scripts/`)

Need `bash`, `curl`, `oha`, `psql` and a running stack; `all.sh` runs the five scenarios in order with `reset.sh` between.
Tokens come from `tokens.sh`; helpers in `lib.sh`.

| Script | Load (oha) | Pass criteria | Watch while it runs |
|---|---|---|---|
| `smoke.sh` | One confirm | Containers healthy, one 201, one WireMock mail, a `booking-api` trace in Tempo, a Patroni leader and sync standby (REST `/cluster`), a log line in Loki | Tempo search, Loki logs |
| `steady.sh` | Reads: `oha -z DUR -q 50 -c 20` on the first seed branch's `/free`; confirms 5/s over 50 branches (`DUR` default 30 s) | Read p99 < 200 ms, no read errors, every confirm 201 | `PoolWaitHigh`, Hikari wait metric, Traefik latency, API CPU |
| `storm.sh` | 500 parallel `oha -n 1`, distinct tokens, one advisor, one slot (`N`) | One 201, 499 x 409, one booking, one outbox row, one mail | Pool wait, 409 count in Traefik, lock waits on the branch row, Tempo traces of the losing requests |
| `retry.sh` | Same confirm 5x in parallel, one customer | Five 201, one booking, one outbox row | Traces: one insert, four replays |
| `closure-race.sh` | `N` (200) confirms at 20/s plus three closures posted 2 s apart, same day | No live booking overlaps a closure within 30 s; three closures exist | Exclusive-lock waits, `RESCHEDULED`/`CANCELLED` outbox rows, WireMock mail count |
| `failover.sh` | ~5 confirms/s for `DUR` (60 s); at +10 s kill `api1`, at +25 s kill the Patroni leader | Every 201 present in the DB; no error before first kill | `DatabaseWithoutStandby` firing after the leader dies, Traefik 5xx, SSE RESYNC, `patronictl` / `:8008/primary` |
| `reset.sh` | none | Truncates bookings, outbox, audit, closures, customers; restores advisor skills; clears WireMock journal | |

`storm.sh` removes advisor skills for the test; run `reset.sh` before the next scenario (`all.sh` does).
