package booking

import booking.platform.infrastructure.auth.AuthSetup
import booking.platform.infrastructure.persistence.Db
import java.time.Clock

/**
 * What a test replaces when it builds a [CompositionRoot]; production passes none. Each member replaces exactly one
 * root member, read by the wiring that owns it.
 *
 * @property db replaces `PlatformWiring.db`, so tests share one migrated schema.
 * @property clock replaces `PlatformWiring.clock`.
 * @property customerAuth replaces the customer token provider.
 * @property staffAuth replaces the staff token provider.
 */
class WiringOverrides(
    val db: (() -> Db)? = null,
    val clock: Clock? = null,
    val customerAuth: AuthSetup? = null,
    val staffAuth: AuthSetup? = null,
)
