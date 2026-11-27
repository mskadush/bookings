package booking

import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import java.time.Clock

/** API server entry point. Migrates, then serves. */
fun main() {
    val redis = redisOf(RedisConfig.fromEnv())
    val db = connect(DbConfig.fromEnv(), RedisCommit(redis))
    db.migrate()
    val cfg = ServerConfig.fromEnv()
    val tier3 = Tier3.fromEnv(redis, Clock.systemUTC())
    embeddedServer(Netty, port = cfg.port) {
        module(
            db,
            Clock.systemUTC(),
            jwks(cfg.customerIssuer, cfg.customerJwks, cfg.audience),
            jwks(cfg.staffIssuer, cfg.staffJwks, cfg.audience),
            tier3,
        )
    }.start(wait = true)
}
