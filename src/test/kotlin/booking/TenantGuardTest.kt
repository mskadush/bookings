package booking

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TenantGuardTest {
    private val directory = Directory.parse("""{"bank-uk":"uk","bank-de":"de"}""")
    private val uk = TenantGuard("uk", directory)

    private fun jwt(claim: String, tenant: String?) = JWT.decode(
        JWT.create().withSubject("s").apply { if (tenant != null) withClaim(claim, tenant) }.sign(Algorithm.HMAC256("k")),
    )

    @Test
    fun `the directory maps a bank to its region and knows only banks`() {
        assertEquals("de", directory.regionOf("bank-de"))
        assertNull(directory.regionOf("bank-fr"))
        assertNull(directory.regionOf(null))
    }

    @Test
    fun `a token is accepted only in the region its tenant is homed in`() {
        assertTrue(uk.accepts(jwt(CUSTOMER_TENANT, "bank-uk"), CUSTOMER_TENANT))
        assertFalse(uk.accepts(jwt(CUSTOMER_TENANT, "bank-de"), CUSTOMER_TENANT))
        assertTrue(TenantGuard("de", directory).accepts(jwt(CUSTOMER_TENANT, "bank-de"), CUSTOMER_TENANT))
    }

    @Test
    fun `an unknown tenant, a missing claim or the wrong claim is refused`() {
        assertFalse(uk.accepts(jwt(CUSTOMER_TENANT, "bank-fr"), CUSTOMER_TENANT))
        assertFalse(uk.accepts(jwt(CUSTOMER_TENANT, null), CUSTOMER_TENANT))
        assertFalse(uk.accepts(jwt(STAFF_TENANT, "bank-uk"), CUSTOMER_TENANT), "a staff claim is no customer tenant")
        assertTrue(uk.accepts(jwt(STAFF_TENANT, "bank-uk"), STAFF_TENANT))
    }

    @Test
    fun `a malformed directory is an error, not an empty one`() {
        assertFailsWith<Exception> { Directory.parse("[1]") }
    }
}
