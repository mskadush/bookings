package booking.modules.booking.outbound.events

import booking.models.BranchId
import booking.platform.infrastructure.config.DbConfig
import booking.platform.infrastructure.persistence.PgSignal
import booking.platform.infrastructure.persistence.pgListen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import java.sql.Connection
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private const val BUFFER = 64
private const val RESYNC = """{"event":"RESYNC"}"""
private const val CHANNEL_PREFIX = "branch_"

/**
 * The one LISTEN connection of this process, fanned out to the SSE streams of each branch.
 *
 * It collects [pgListen], which reopens the connection after any failure. Every reconnect sends a RESYNC event to
 * all streams: NOTIFY is not durable, so clients refetch.
 */
class BranchNotificationSource(private val cfg: DbConfig) : AutoCloseable {
    private val flows = ConcurrentHashMap<UUID, MutableSharedFlow<String>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** True while a LISTEN connection is open. */
    @Volatile var listening = false
        private set

    init {
        scope.launch { pgListen(cfg, ::branchChannels).collect(::onSignal) }
    }

    /** The payloads of one branch: NOTIFY payloads, and RESYNC after a reconnect. */
    fun events(branchId: BranchId): Flow<String> = flow(branchId.value).asSharedFlow()

    override fun close() = scope.cancel()

    private fun onSignal(signal: PgSignal) {
        when (signal) {
            PgSignal.Connected -> {
                listening = true
                flows.values.forEach { it.tryEmit(RESYNC) }
            }
            PgSignal.Lost -> listening = false
            is PgSignal.Notice -> {
                val branchId = UUID.fromString(signal.channel.removePrefix(CHANNEL_PREFIX))
                flow(branchId).tryEmit(signal.payload)
            }
        }
    }

    private fun flow(branchId: UUID) = flows.computeIfAbsent(branchId) {
        MutableSharedFlow(extraBufferCapacity = BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    }

    private fun branchChannels(c: Connection): List<String> = c.createStatement().use { st ->
        st.executeQuery("SELECT id FROM branch").use { rs ->
            generateSequence { if (rs.next()) "$CHANNEL_PREFIX${rs.getObject(1, UUID::class.java)}" else null }.toList()
        }
    }
}
