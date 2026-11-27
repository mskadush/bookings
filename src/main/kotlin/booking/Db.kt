package booking

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.Instant
import java.time.ZoneOffset
import javax.sql.DataSource

/** Told, after a branch transaction commits, which branch changed and the event payloads it wrote. */
typealias AfterCommit = (branchId: Long, payloads: List<String>) -> Unit

/** Pooled Postgres access. Every call borrows a connection and returns it. */
class Db(val ds: DataSource, val cfg: DbConfig, val afterCommit: AfterCommit = { _, _ -> }) : AutoCloseable {
    /** Closes the pool. */
    override fun close() = (ds as? AutoCloseable)?.close() ?: Unit

    /** Runs [block] in one transaction: commit on return, rollback on any throw. */
    fun <T> tx(block: (Connection) -> T): T = ds.connection.use { c ->
        c.autoCommit = false
        var committed = false
        try {
            val result = block(c)
            c.commit()
            committed = true
            result
        } finally {
            if (!committed) c.rollback()
        }
    }

    /** Runs [block] on an autocommit connection. */
    fun <T> read(block: (Connection) -> T): T = ds.connection.use(block)
}

/** A pool beats the bare driver: a connection per request would pay login every time. */
fun connect(cfg: DbConfig, afterCommit: AfterCommit = { _, _ -> }): Db = Db(
    HikariDataSource(
        HikariConfig().apply {
            jdbcUrl = cfg.url
            if (cfg.user.isNotBlank()) username = cfg.user
            if (cfg.password.isNotBlank()) password = cfg.password
            maximumPoolSize = cfg.poolSize
        },
    ),
    cfg,
    afterCommit,
)

// Every JDBC parameter type we bind (numbers, text, booleans, dates) is Comparable.
private fun PreparedStatement.bind(args: Array<out Comparable<*>>) {
    args.forEachIndexed { i, a -> setObject(i + 1, if (a is Instant) a.atOffset(ZoneOffset.UTC) else a) }
}

/** Runs a query and maps every row. */
fun <T> Connection.query(sql: String, vararg args: Comparable<*>, map: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { ps ->
        ps.bind(args)
        ps.executeQuery().use { rs -> buildList { while (rs.next()) add(map(rs)) } }
    }

/** Runs an INSERT, UPDATE or DELETE and returns the row count. */
fun Connection.update(sql: String, vararg args: Comparable<*>): Int =
    prepareStatement(sql).use { ps ->
        ps.bind(args)
        ps.executeUpdate()
    }
