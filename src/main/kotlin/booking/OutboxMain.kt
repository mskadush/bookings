package booking

import booking.platform.infrastructure.config.AppConfig
import kotlinx.coroutines.runBlocking

/** Outbox worker entry point: config, then the listener until the process stops. */
fun main() = runBlocking {
    CompositionRoot(AppConfig.load()).booking.listener.run()
}
