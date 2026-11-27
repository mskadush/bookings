# Observability

Differences from [Tier 1](../tier-1/observability.md).

- Each region runs its own Prometheus, Loki and Tempo (host ports: uk as Tier 1, de plus 1000). One global Grafana
  (`compose.edge.yaml`, port 3000) has a datasource per region (`prometheus-uk`, `prometheus-de`, ...), reached over the
  `booking-edge` network. It sees metrics, logs and traces, which carry IDs, not customer data.
- The edge logs `time method path status region` and never the Authorization header or the query string.
- Waiting-room transitions are logged once each with the branch ID (`waiting room of branch 1 is now on`) and customers
  dropped from a queue with the reason code. No customer subject is logged.
- No new metrics or alerts: the app has no metrics library (as in Tier 1), so a waiting-room-engaged gauge, queue length
  and admit rate are not exported. `scripts/hot.sh` measures through HTTP statuses and SQL instead.

## Scenarios (`scripts/`)

| Script | Proves |
|---|---|
| `edge.sh` | tokens routed by tenant, unknown tenant 403, a region refuses a foreign tenant |
| `residency.sh` | customers of two regions book the same time independently, mail leaves from each regional account, edge log and directory hold no address |
| `hot.sh` | thousands of confirm attempts for 2 advisors: room engages, 409 falls to 0 (429 instead), HELD plus CONFIRMED never exceeds the free times, expired holds swept |
| `redis-failover.sh` | Redis primary frozen (`docker pause`): replica promoted, picker 200 throughout, publishing follows, old primary rejoins as replica |

`scripts/all.sh` runs the Tier 1 scenarios first, then these. Scripts take `REGION` (default uk) and `BANK`.
