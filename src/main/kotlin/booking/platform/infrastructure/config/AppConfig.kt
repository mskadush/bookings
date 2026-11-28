package booking.platform.infrastructure.config

import kotlinx.serialization.Serializable
import za.skadush.framework.config.ConfigLoader

/** Database settings. The URL may list several hosts. */
@Serializable
data class DbConfig(
    val url: String,
    val user: String,
    val password: String,
    val poolSize: Int,
    val connectionTimeoutMs: Long,
)

/** One token issuer and the URL of its key set. */
@Serializable
data class IssuerConfig(val issuer: String, val jwksUrl: String)

/** The audience both issuers' tokens must carry. */
@Serializable
data class TokenConfig(val audience: String)

/** Where the mail provider is and the key it takes. */
@Serializable
data class SendGridConfig(val url: String, val apiKey: String)

/** The sender of every mail. */
@Serializable
data class MailFromConfig(val from: String)

/**
 * The whole application config. No defaults here: `application.conf` holds every default, and a key with no value
 * there (the URLs, the issuers, the API key) is required from the environment. Env names are the key path in upper
 * snake case, so `db.pool-size` is `DB_POOL_SIZE`.
 */
@Serializable
data class AppConfig(
    val port: Int,
    val db: DbConfig,
    val token: TokenConfig,
    val customer: IssuerConfig,
    val staff: IssuerConfig,
    val sendgrid: SendGridConfig,
    val mail: MailFromConfig,
) {
    companion object {
        /** Reads `application.conf` and the process environment; a bad or missing key stops the boot, naming itself. */
        fun load(env: Map<String, String>? = null): AppConfig {
            val loader = ConfigLoader(serializer())
            return (if (env == null) loader.load(overlay = null) else loader.load(overlay = null, env = env)).value
        }
    }
}
