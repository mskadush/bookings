package booking.platform.infrastructure.config

import za.skadush.framework.models.ModulithException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ConfigTest {
    private val env = mapOf(
        "DB_URL" to "jdbc:postgresql://db/booking",
        "CUSTOMER_ISSUER" to "https://customers",
        "CUSTOMER_JWKS_URL" to "https://customers/jwks",
        "STAFF_ISSUER" to "https://staff",
        "STAFF_JWKS_URL" to "https://staff/jwks",
        "SENDGRID_API_KEY" to "key",
    )

    @Test
    fun `the committed file decodes with only the required keys set`() {
        val cfg = AppConfig.load(env)
        assertEquals(8080, cfg.port)
        assertEquals(DbConfig("jdbc:postgresql://db/booking", "", "", 10), cfg.db)
        assertEquals("booking", cfg.token.audience)
        assertEquals(IssuerConfig("https://staff", "https://staff/jwks"), cfg.staff)
        assertEquals("bookings@example.com", cfg.mail.from)
    }

    @Test
    fun `a missing key lists itself`() {
        val e = assertFailsWith<ModulithException> { AppConfig.load(env - "DB_URL" - "SENDGRID_API_KEY") }
        assertEquals("config_invalid", e.errorCode)
        assertTrue("db.url" in e.metadata && "sendgrid.api-key" in e.metadata, e.metadata.toString())
        assertTrue("DB_URL" in e.metadata.getValue("db.url"))
    }

    @Test
    fun `an env name overrides the file`() {
        val cfg = AppConfig.load(env + mapOf("PORT" to "9090", "DB_POOL_SIZE" to "3", "TOKEN_AUDIENCE" to "bank"))
        assertEquals(9090, cfg.port)
        assertEquals(3, cfg.db.poolSize)
        assertEquals("bank", cfg.token.audience)
    }
}
