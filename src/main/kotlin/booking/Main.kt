package booking

import booking.platform.infrastructure.auth.jwks
import booking.platform.infrastructure.config.AppConfig
import booking.platform.infrastructure.ktor.module
import booking.platform.infrastructure.persistence.connect
import booking.platform.infrastructure.persistence.migrate
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import java.time.Clock

/** API server entry point. Migrates, then serves. */
fun main() {
    val cfg = AppConfig.load()
    val db = connect(cfg.db)
    db.migrate()
    embeddedServer(Netty, port = cfg.port) {
        module(
            db,
            Clock.systemUTC(),
            jwks(cfg.customer.issuer, cfg.customer.jwksUrl, cfg.token.audience),
            jwks(cfg.staff.issuer, cfg.staff.jwksUrl, cfg.token.audience),
        )
    }.start(wait = true)
}
