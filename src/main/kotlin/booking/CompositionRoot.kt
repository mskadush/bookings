package booking

import booking.platform.infrastructure.config.AppConfig

/**
 * Builds the platform and the booking module; no instance is built here, each member is built on first read.
 *
 * @param config the decoded configuration.
 * @param overrides test replacements; production passes none.
 */
class CompositionRoot(config: AppConfig, overrides: WiringOverrides = WiringOverrides()) {
    /** The pool, clock, token providers and edge. */
    val platform = PlatformWiring(config, overrides)

    /** The booking module. */
    val booking = BookingWiring(platform)
}
