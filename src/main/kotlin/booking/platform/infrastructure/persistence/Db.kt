package booking.platform.infrastructure.persistence

import booking.platform.infrastructure.config.DbConfig
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.slf4j.LoggerFactory
import java.sql.Connection
import java.sql.SQLException
import javax.sql.DataSource

private val log = LoggerFactory.getLogger("booking.db")

/**
 * Pooled Postgres access through Exposed. Every transaction borrows a connection and returns it.
 *
 * Nested transactions are savepoints and a failed block is never retried, so a constraint clash surfaces at once.
 */
class Db(val ds: DataSource, val cfg: DbConfig) : AutoCloseable {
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

    /**
     * Runs [block] in one transaction: commit on return, rollback on any throw. A lost or unobtainable connection
     * surfaces as 500 `database_unavailable` (see [unavailable]); this is the one place that maps it.
     */
    fun <T> tx(block: JdbcTransaction.() -> T): T = try {
        transaction(database, statement = block)
    } catch (e: SQLException) {
        val unreachable = unavailable(e) ?: throw e
        log.warn("database unavailable: {}", e.toString())
        throw unreachable
    }
}

/** Runs [block] under a savepoint inside the open transaction: a SQL failure undoes only [block]. */
fun <T> attempt(block: () -> T): T = transaction { block() }

/** A pool beats the bare driver: a connection per request would pay login every time. */
fun connect(cfg: DbConfig): Db = Db(
    HikariDataSource(
        HikariConfig().apply {
            jdbcUrl = cfg.url
            if (cfg.user.isNotBlank()) username = cfg.user
            if (cfg.password.isNotBlank()) password = cfg.password
            maximumPoolSize = cfg.poolSize
            connectionTimeout = cfg.connectionTimeoutMs
        },
    ),
    cfg,
)
