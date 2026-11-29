# Observability

## Signal path

<!-- source: diagrams/signal-path.d2, render with scripts/diagrams.sh -->
![Telemetry signal path](diagrams/signal-path.svg)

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

Outbox retries (`MailDeliveryService.kt:43`) back off by `min(2^attempts, 600)` seconds, computed from the worker's own clock; a stuck mail shows as
rising `attempts` and a later `next_attempt_at` on its `outbox` row, not as a metric.

## Log levels and status codes

One place decides how a failed request is logged: `ApplicationCall.respondFailure` (`ErrorGlue.kt:28`), installed as the
`StatusPages` handler for every `Throwable` (`ApiServer.kt`). Logger `booking.errors`.

| Outcome | Level | Site |
|---|---|---|
| 409 (`ModulithException` with status 409: not found, slot taken, stale version, a broken booking rule, `unknown_reference`, paging) | WARN `409 <code> <metadata>` | `ErrorGlue.kt:37` |
| 5xx (a `ModulithException` 500, or any unexpected exception through the library `ErrorMapping`) | ERROR with the stack trace | `ErrorGlue.kt:39`, the only `log.error` in the app |
| 400, 401, 403 | not logged | refused at parsing or by the auth policies before a service runs |

The workers log at WARN, plus one INFO line per mail sent: `booking.outbox` (`BookingListener.kt` cycle failed and
retried, `SendGridClient.kt:45` send failed for an outbox row, `MailDeliveryService.kt` `sent <EVENT> mail
booking=<bookingId> outbox=<rowId>` after a 2xx answer, which proves a booking went through the outbox) (a lost LISTEN connection is a `PgSignal.Lost` and reconnects silently). Nothing logs
at INFO or DEBUG on the request path.

Status codes behind alerts: a 409 is a business answer, expected at volume (`storm.sh` produces 499 of them), so it never
pages; the WARN line is for tracing one request. A 5xx is a fault: it is the one status that writes an ERROR line, so an
alert on ERROR lines in Loki (`booking.errors`) or on Traefik 5xx means a real failure. No 404 or 422 is produced any more
(see [routes.md](routes.md)). Neither alert exists yet; only the two in `alerts.yml` do.

## Load scripts (`scripts/`)

Need `bash`, `curl`, `oha`, `psql` and a running stack; `all.sh` runs the five scenarios in order with `reset.sh` between.
Tokens come from `tokens.sh`; helpers in `lib.sh`.

| Script | Load (oha) | Pass criteria | Watch while it runs |
|---|---|---|---|
| `smoke.sh` | One confirm | Containers healthy, one 201, one WireMock mail, a `booking-api` trace in Tempo, a Patroni leader and sync standby (REST `/cluster`), a log line in Loki | Tempo search, Loki logs |
| `steady.sh` | Reads: `oha -z DUR -q 50 -c 20` on the first seed branch's `/free`; confirms 5/s over 50 branches (`STEADY_DUR`, 30 s, in `scripts/local.env`) | Read p99 < 200 ms, no read errors, every confirm 201 | `PoolWaitHigh`, Hikari wait metric, Traefik latency, API CPU |
| `storm.sh` | 500 parallel `oha -n 1`, distinct tokens, one advisor, one slot (`STORM_N`, 500) | One 201, 499 x 409, one booking, one outbox row, one mail | Pool wait, 409 count in Traefik, lock waits on the branch row, Tempo traces of the losing requests |
| `retry.sh` | Same confirm 5x in parallel, one customer | Five 201, one booking, one outbox row | Traces: one insert, four replays |
| `opening-hours-race.sh` | `RACE_N` (200) confirms at 20/s plus three opening-hours PUTs 2 s apart, same day, each opening one more gap | No live booking outside every opening span within 30 s; the window holds four spans | Exclusive-lock waits, `RESCHEDULED`/`CANCELLED` outbox rows, WireMock mail count |
| `failover.sh` | ~5 confirms/s for `FAILOVER_DUR` (60 s); at +10 s kill `api1`, at +25 s kill the Patroni node picked by `KILL_ROLE=leader|replica` (required, no default; `KILL_NODE=pg1|pg2` overrides); 10 s client timeout per request; reports time to the first 201 completing after the kill, longest request and counts of `database_unavailable`, other 5xx, timeouts | Every 201 present in the DB; no timeout; every non-201 is the api1 kill's 502/504, the in-flight 500 or a `database_unavailable` 500 | `DatabaseWithoutStandby` firing after the leader dies, Traefik 5xx, SSE RESYNC, `patronictl` / `:8008/primary` |
| `reset.sh` | none | Truncates bookings, outbox, audit, customers; restores advisor skills; clears WireMock journal | |

`storm.sh` removes advisor skills for the test; run `reset.sh` before the next scenario (`all.sh` does).
