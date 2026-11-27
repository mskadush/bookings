package booking

import booking.platform.infrastructure.config.AppConfig

/** Outbox worker entry point: config, then the listener loop. */
fun main() {
    CompositionRoot(AppConfig.load()).booking.listener.run()
}
