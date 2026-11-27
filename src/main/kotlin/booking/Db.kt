package booking

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.opentelemetry.api.GlobalOpenTelemetry
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.Connection
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import javax.sql.DataSource

private const val EXCLUSION_VIOLATION = "23P01"
private const val UNIQUE_VIOLATION = "23505"
private const val FOREIGN_KEY_VIOLATION = "23503"

/** The constraint a failed statement broke, from its SQLState. */
enum class Violation(val sqlState: String) {
    /** The `booking_no_overlap` exclusion constraint: the advisor is busy then. */
    OVERLAP(EXCLUSION_VIOLATION),

    /** A unique index, such as `booking_one_per_day`. */
    UNIQUE(UNIQUE_VIOLATION),

    /** A foreign key that points at nothing. */
    MISSING_REFERENCE(FOREIGN_KEY_VIOLATION),
}

/** The [Violation] behind this failure, or null for any other SQL error. */
val ExposedSQLException.violation: Violation? get() = Violation.entries.firstOrNull { it.sqlState == sqlState }

private const val CONNECTION_TIMEOUT_MILLIS = 5_000L
private const val VALIDATION_TIMEOUT_MILLIS = 2_000L
private const val KEEPALIVE_MILLIS = 15_000L
private const val CONNECT_SECONDS = "3"
private const val RECHECK_SECONDS = "2"

/** Told, after a branch transaction commits, which branch changed, the event payloads it wrote and the days it changed
 * (null: the whole branch). */
typealias AfterCommit = (branchId: Long, payloads: List<String>, days: Set<LocalDate>?) -> Unit

/**
 * Pooled Postgres access through Exposed. Every transaction borrows a connection and returns it.
 *
 * Nested transactions are savepoints and a failed block is never retried, so a constraint clash surfaces at once.
 */
class Db(val ds: DataSource, val cfg: DbConfig, val afterCommit: AfterCommit = { _, _, _ -> }) : AutoCloseable {
    /** Called after each branch commit with the branch and the days it changed, null for all (see [inBranchTx]). */
    val onBranchCommit = CopyOnWriteArrayList<(Long, Set<LocalDate>?) -> Unit>()

    private val database = Database.connect(
        ds,
        databaseConfig = DatabaseConfig {
            useNestedTransactions = true
            defaultMaxAttempts = 1
            defaultIsolationLevel = Connection.TRANSACTION_READ_COMMITTED
        },
    )

    /** Closes the pool. */
    override fun close() {
        TransactionManager.closeAndUnregister(database)
        (ds as? AutoCloseable)?.close()
    }

    /** Runs [block] in one transaction: commit on return, rollback on any throw. */
    fun <T> tx(block: JdbcTransaction.() -> T): T = transaction(database, statement = block)
}

/** Runs [block] under a savepoint inside the open transaction: a SQL failure undoes only [block]. */
internal fun <T> attempt(block: () -> T): T = transaction { block() }

/** A pool beats the bare driver: a connection per request would pay login every time. */
fun connect(cfg: DbConfig, afterCommit: AfterCommit = { _, _, _ -> }): Db = Db(
    HikariDataSource(
        HikariConfig().apply {
            jdbcUrl = cfg.url
            if (cfg.user.isNotBlank()) username = cfg.user
            if (cfg.password.isNotBlank()) password = cfg.password
            maximumPoolSize = cfg.poolSize
            // A failover must not stall the pool: a dead host's connect gives up fast (the driver default is 10 s
            // per host), a host that failed is retried soon, and idle connections are probed so dead ones go.
            connectionTimeout = CONNECTION_TIMEOUT_MILLIS
            validationTimeout = VALIDATION_TIMEOUT_MILLIS
            keepaliveTime = KEEPALIVE_MILLIS
            addDataSourceProperty("connectTimeout", CONNECT_SECONDS)
            addDataSourceProperty("hostRecheckSeconds", RECHECK_SECONDS)
            metricsTrackerFactory = PoolWaitMetrics(GlobalOpenTelemetry.getMeter("booking"))
        },
    ),
    cfg,
    afterCommit,
)
