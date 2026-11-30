package booking

import booking.platform.infrastructure.config.AppConfig
import booking.platform.infrastructure.ktor.module
import booking.platform.infrastructure.persistence.migrate
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty

/** API server entry point. Migrates, then serves. */
fun main() {
    val root = CompositionRoot(AppConfig.load())
    root.platform.db.migrate()
    embeddedServer(Netty, port = root.platform.config.port) { module(root) }.start(wait = true)
}
