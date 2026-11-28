package booking.platform.infrastructure.persistence

import booking.platform.infrastructure.config.DbConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.retryWhen
import org.postgresql.PGConnection
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.Properties

private const val POLL_MILLIS = 1000
private const val MIN_BACKOFF_MILLIS = 500L
private const val MAX_BACKOFF_MILLIS = 15_000L
private const val MAX_DOUBLINGS = 5
private const val CONNECT_SECONDS = "5"
private const val SOCKET_SECONDS = "30"
private val LOG = System.getLogger("booking.pglisten")

/** What a [pgListen] flow says: the connection state, and the notifications that arrive on it. */
sealed class PgSignal {
    /** A LISTEN connection is open. Each one after the first follows a loss, so listeners resync: NOTIFY is lossy. */
    data object Connected : PgSignal()

    /** The connection was lost; the flow reconnects after a backoff. */
    data object Lost : PgSignal()

    /** A NOTIFY of [payload] on [channel], delivered after its transaction committed. */
    class Notice(val channel: String, val payload: String) : PgSignal()
}

/**
 * The notifications of one Postgres LISTEN connection, as a cold flow: collecting it opens the connection, cancelling
 * it closes it.
 *
 * The connection is opened outside the pool, from the same (multi-host, primary-only) URL. [channels] names what to
 * LISTEN on and is asked again whenever the connection is idle, so channels that appear later are picked up. After
 * any SQL failure the flow emits [PgSignal.Lost], waits with a doubling backoff (capped), and reconnects.
 */
fun pgListen(cfg: DbConfig, channels: (Connection) -> List<String>): Flow<PgSignal> = flow {
    open(cfg).use { c ->
        val pg = c.unwrap(PGConnection::class.java)
        val known = HashSet<String>()
        subscribe(c, known, channels)
        emit(PgSignal.Connected)
        while (true) {
            currentCoroutineContext().ensureActive()
            val got = pg.getNotifications(POLL_MILLIS)
            if (got.isNullOrEmpty()) subscribe(c, known, channels)
            got?.forEach { emit(PgSignal.Notice(it.name, it.parameter)) }
        }
    }
}.retryWhen { cause, attempt ->
    if (cause !is SQLException) return@retryWhen false
    LOG.log(System.Logger.Level.WARNING, "LISTEN connection lost, reconnecting", cause)
    emit(PgSignal.Lost)
    delay((MIN_BACKOFF_MILLIS shl minOf(attempt, MAX_DOUBLINGS.toLong()).toInt()).coerceAtMost(MAX_BACKOFF_MILLIS))
    true
}.flowOn(Dispatchers.IO)

private fun open(cfg: DbConfig): Connection {
    val props = Properties().apply {
        if (cfg.user.isNotBlank()) setProperty("user", cfg.user)
        if (cfg.password.isNotBlank()) setProperty("password", cfg.password)
        setProperty("tcpKeepAlive", "true")
        setProperty("connectTimeout", CONNECT_SECONDS)
        setProperty("socketTimeout", SOCKET_SECONDS)
    }
    return DriverManager.getConnection(cfg.url, props)
}

// On a demoted primary the connection stays up but LISTEN is useless: fail so the next connect finds the primary.
private fun subscribe(c: Connection, known: MutableSet<String>, channels: (Connection) -> List<String>) {
    c.createStatement().use { st ->
        val recovering = st.executeQuery("SELECT pg_is_in_recovery()").use { it.next() && it.getBoolean(1) }
        if (recovering) throw SQLException("not the primary")
        channels(c).filter { known.add(it) }.forEach { st.execute("LISTEN \"$it\"") }
    }
}
