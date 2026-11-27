package booking

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.postgresql.PGConnection
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

private const val POLL_MILLIS = 1000
private const val RETRY_MILLIS = 1000L
private const val BUFFER = 64
private const val RESYNC = """{"event":"RESYNC"}"""
private const val CONNECT_SECONDS = "5"
private const val SOCKET_SECONDS = "30"
private val LOG = System.getLogger("booking.events")

/**
 * The one LISTEN connection of this process, fanned out to the SSE streams of each branch.
 *
 * The connection is opened outside the pool, from the same (multi-host, primary-only) URL, and is reopened
 * after any failure. Every reopen sends a RESYNC event to all streams: NOTIFY is not durable, so clients refetch.
 * [onChange] runs after the commit that sent each NOTIFY, with its branch and payload; with a null branch after a
 * reconnect (events may be lost).
 */
class BranchEvents(
    private val cfg: DbConfig,
    private val onChange: (branchId: Long?, payload: String) -> Unit = { _, _ -> },
) : EventSource {
    private val flows = ConcurrentHashMap<Long, MutableSharedFlow<String>>()

    @Volatile private var running = true

    /** True while a LISTEN connection is open. */
    @Volatile var listening = false
        private set

    init {
        thread(isDaemon = true, name = "branch-events") { keepListening() }
    }

    /** The payloads of one branch: NOTIFY payloads, and RESYNC after a reconnect. */
    override fun events(branchId: Long): Flow<String> = flow(branchId).asSharedFlow()

    override fun close() {
        running = false
    }

    private fun flow(branchId: Long) = flows.computeIfAbsent(branchId) {
        MutableSharedFlow(extraBufferCapacity = BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    }

    private fun keepListening() {
        while (running) {
            try {
                listen()
            } catch (e: SQLException) {
                LOG.log(System.Logger.Level.WARNING, "LISTEN connection lost, reconnecting", e)
            }
            listening = false
            if (running) Thread.sleep(RETRY_MILLIS)
        }
    }

    private fun open(): Connection {
        val props = Properties().apply {
            if (cfg.user.isNotBlank()) setProperty("user", cfg.user)
            if (cfg.password.isNotBlank()) setProperty("password", cfg.password)
            setProperty("tcpKeepAlive", "true")
            setProperty("connectTimeout", CONNECT_SECONDS)
            setProperty("socketTimeout", SOCKET_SECONDS)
        }
        return DriverManager.getConnection(cfg.url, props)
    }

    private fun listen() {
        open().use { c ->
            val pg = c.unwrap(PGConnection::class.java)
            val known = HashSet<Long>()
            sync(c, known)
            listening = true
            onChange(null, RESYNC)
            flows.values.forEach { it.tryEmit(RESYNC) }
            while (running) {
                val got = pg.getNotifications(POLL_MILLIS)
                if (got.isNullOrEmpty()) sync(c, known)
                got?.forEach { n ->
                    n.name.removePrefix("branch_").toLongOrNull()?.let {
                        onChange(it, n.parameter)
                        flow(it).tryEmit(n.parameter)
                    }
                }
            }
        }
    }

    // On a demoted primary the connection stays up but LISTEN is useless: leave so the next connect finds the primary.
    private fun sync(c: Connection, known: MutableSet<Long>) {
        c.createStatement().use { st ->
            val recovering = st.executeQuery("SELECT pg_is_in_recovery()").use { it.next() && it.getBoolean(1) }
            if (recovering) throw SQLException("not the primary")
            val ids = st.executeQuery("SELECT id FROM branch").use { rs ->
                generateSequence { if (rs.next()) rs.getLong(1) else null }.toList()
            }
            ids.filter { known.add(it) }.forEach { st.execute("LISTEN branch_$it") }
        }
    }
}
