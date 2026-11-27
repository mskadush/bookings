package booking

import com.zaxxer.hikari.metrics.IMetricsTracker
import com.zaxxer.hikari.metrics.MetricsTrackerFactory
import com.zaxxer.hikari.metrics.PoolStats
import io.opentelemetry.api.metrics.Meter

private const val NANOS_PER_MILLI = 1_000_000.0

/**
 * Time a caller waited for a pooled connection, as the histogram `booking.db.pool.wait_ms`
 * (Prometheus `booking_db_pool_wait_ms_bucket`). Our own name: the agent's Hikari metric name differs by version.
 */
class PoolWaitMetrics(meter: Meter) : MetricsTrackerFactory {
    private val wait = meter.histogramBuilder("booking.db.pool.wait_ms").setDescription("Pool wait, ms").build()

    override fun create(poolName: String, poolStats: PoolStats) = object : IMetricsTracker {
        override fun recordConnectionAcquiredNanos(elapsedAcquiredNanos: Long) =
            wait.record(elapsedAcquiredNanos / NANOS_PER_MILLI)
    }
}
