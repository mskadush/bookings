package booking

import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import java.time.Clock

/** API server entry point. Migrates, then serves. */
fun main() {
    val db = connect(DbConfig.fromEnv())
    db.migrate()
    val cfg = ServerConfig.fromEnv()
    embeddedServer(Netty, port = cfg.port) {
        module(
            db,
            Clock.systemUTC(),
            jwks(cfg.customerIssuer, cfg.customerJwks),
            jwks(cfg.staffIssuer, cfg.staffJwks),
        )
    }.start(wait = true)
}
