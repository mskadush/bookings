package booking

import booking.platform.infrastructure.auth.AuthSetup
import booking.platform.infrastructure.auth.claimVocabulary
import booking.platform.infrastructure.auth.jwks
import booking.platform.infrastructure.config.AppConfig
import booking.platform.infrastructure.persistence.Db
import booking.platform.infrastructure.persistence.connect
import io.github.bucket4j.Bandwidth
import io.github.bucket4j.Bucket
import za.skadush.framework.authz.AuthzEngine
import za.skadush.framework.authz.InProcessRegistry
import za.skadush.framework.context.ContextGate
import za.skadush.framework.http.EdgeKit
import za.skadush.framework.http.EndpointDefiner
import java.time.Clock
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

private const val REQUESTS_PER_MINUTE = 1000L
private const val MAX_BODY_BYTES = 1_048_576L

/**
 * What every module shares: the pool, the clock, the token providers and the edge. Each member is built on first read.
 *
 * @param config the decoded configuration.
 * @param overrides test replacements; production passes none.
 */
class PlatformWiring(val config: AppConfig, private val overrides: WiringOverrides) {
    /** The connection pool. */
    val db: Db by lazy { overrides.db?.invoke() ?: connect(config.db) }

    /** The clock every service reads. */
    val clock: Clock by lazy { overrides.clock ?: Clock.systemUTC() }

    /** How customer tokens are verified. */
    val customerAuth: AuthSetup by lazy {
        overrides.customerAuth ?: jwks(config.customer.issuer, config.customer.jwksUrl, config.token.audience)
    }

    /** How staff tokens are verified. */
    val staffAuth: AuthSetup by lazy {
        overrides.staffAuth ?: jwks(config.staff.issuer, config.staff.jwksUrl, config.token.audience)
    }

    /** The authorization engine the gate runs. */
    val engine by lazy { AuthzEngine() }

    /**
     * Defines the endpoints. The registry is the one the REST adapter owns and no boot scan reads: the edge verb
     * registers each action once, in the routing tree, so the action is never registered twice.
     */
    val endpoints by lazy { EndpointDefiner(ContextGate(engine), InProcessRegistry()) }

    /** The edge the route verbs run on, with one rate-limit bucket per key. */
    val edgeKit by lazy {
        val buckets = ConcurrentHashMap<String, Bucket>()
        val limit = Bandwidth.builder()
            .capacity(REQUESTS_PER_MINUTE)
            .refillGreedy(REQUESTS_PER_MINUTE, Duration.ofMinutes(1))
            .build()
        EdgeKit(
            gate = ContextGate(engine),
            vocabulary = claimVocabulary(),
            rateLimitBucket = { key -> buckets.computeIfAbsent(key) { Bucket.builder().addLimit(limit).build() } },
            maxBodyBytes = MAX_BODY_BYTES,
            activeProfiles = emptySet(),
            testRouteProfiles = emptySet(),
        )
    }
}
