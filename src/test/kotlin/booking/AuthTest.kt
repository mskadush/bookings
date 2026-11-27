package booking

import booking.models.BranchId
import booking.modules.booking.inbound.http.models.ConfirmRequest
import booking.platform.infrastructure.auth.jwks
import booking.platform.infrastructure.ktor.module
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.TestInstance
import java.math.BigInteger
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.Date
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val KEY_BITS = 2048
private const val HOUR_MILLIS = 3_600_000L
private const val AUDIENCE = "booking"

/** An RSA key and the JWKS document that publishes it. */
private class Issuer(val name: String) {
    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(KEY_BITS) }.generateKeyPair()

    private fun b64(n: BigInteger) = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(n.toByteArray().dropWhile { it == 0.toByte() }.toByteArray())

    val jwks: String = (pair.public as RSAPublicKey).let {
        """{"keys":[{"kty":"RSA","kid":"k1","use":"sig","alg":"RS256",""" +
            """"n":"${b64(it.modulus)}","e":"${b64(it.publicExponent)}"}]}"""
    }

    fun token(
        subject: String,
        roles: List<String> = listOf("staff"),
        expiresInMillis: Long = HOUR_MILLIS,
        audience: String = AUDIENCE,
    ): String =
        JWT.create().withKeyId("k1").withIssuer(name).withAudience(audience).withSubject(subject)
            .withClaim("email", "$subject@example.com")
            .withArrayClaim("roles", roles.toTypedArray())
            .withExpiresAt(Date(System.currentTimeMillis() + expiresInMillis))
            .sign(Algorithm.RSA256(null, pair.private as RSAPrivateKey))
}

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuthTest {
    private val db = TestDb.create()
    private val customerIdp = Issuer("https://customers.test")
    private val staffIdp = Issuer("https://entra.test")
    private val jwksServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        for ((path, idp) in mapOf("/customer" to customerIdp, "/staff" to staffIdp)) {
            createContext(path) { ex ->
                val bytes = idp.jwks.toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
        }
        start()
    }
    private val base = "http://127.0.0.1:${jwksServer.address.port}"
    private val f = Fixture(db)
    private val elsewhere = Fixture(db)
    private val booking =
        db.confirm(CLOCK, caller(), ConfirmRequest(f.branchId, f.typeId, f.at(TUESDAY, 10)))

    @AfterAll
    fun stop() = jwksServer.stop(0)

    private fun assign(
        subject: String,
        branchId: BranchId,
        role: String,
        from: String = "2029-01-01",
        to: String = "2031-01-01",
    ) {
        db.exec(
            "INSERT INTO staff_assignment (staff_subject, branch_id, valid_from, valid_to, role) " +
                "VALUES (?, ?, ?::date, ?::date, ?)",
            subject, branchId, from, to, role,
        )
    }

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application {
            module(
                testRoot(
                    db,
                    customerAuth = jwks(customerIdp.name, "$base/customer", AUDIENCE),
                    staffAuth = jwks(staffIdp.name, "$base/staff", AUDIENCE),
                ),
            )
        }
        block()
    }

    private suspend fun ApplicationTestBuilder.cancel(token: String?, version: Int = booking.version): HttpResponse =
        client.post("/staff/bookings/${booking.id}/cancel") {
            token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
            contentType(ContentType.Application.Json)
            setBody("""{"version":$version}""")
        }

    @Test
    fun `no token is 401, a token of the wrong kind is 403`() = app {
        assertEquals(HttpStatusCode.Unauthorized, cancel(null).status)
        assertEquals(HttpStatusCode.Forbidden, cancel(customerIdp.token("someone")).status)
        assertEquals(HttpStatusCode.Unauthorized, cancel(staffIdp.token("late", expiresInMillis = -HOUR_MILLIS)).status)
        val asStaff = client.get("/types") { header(HttpHeaders.Authorization, "Bearer ${staffIdp.token("s")}") }
        assertEquals(HttpStatusCode.Forbidden, asStaff.status)
    }

    @Test
    fun `a token for another audience is 401`() = app {
        assign("wrong-aud", f.branchId, "staff")
        assertEquals(HttpStatusCode.Unauthorized, cancel(staffIdp.token("wrong-aud", audience = "someone-else")).status)
        assertEquals(HttpStatusCode.Conflict, cancel(staffIdp.token("wrong-aud"), version = 99).status)
    }

    @Test
    fun `staff without an assignment, or with one for another branch, get 403`() = app {
        assertEquals(HttpStatusCode.Forbidden, cancel(staffIdp.token("nobody")).status)
        assign("far-away", elsewhere.branchId, "manager")
        assertEquals(HttpStatusCode.Forbidden, cancel(staffIdp.token("far-away")).status)
    }

    @Test
    fun `an expired or not yet valid assignment is 403`() = app {
        assign("expired", f.branchId, "staff", from = "2020-01-01", to = "2029-12-31")
        assign("future", f.branchId, "staff", from = "2030-01-02", to = "2031-01-01")
        assertEquals(HttpStatusCode.Forbidden, cancel(staffIdp.token("expired")).status)
        assertEquals(HttpStatusCode.Forbidden, cancel(staffIdp.token("future")).status)
    }

    @Test
    fun `staff with no assignment get 409 booking_not_found on an unknown booking, before the branch check`() = app {
        val unknown = client.post("/staff/bookings/${UUID.randomUUID()}/cancel") {
            header(HttpHeaders.Authorization, "Bearer ${staffIdp.token("nobody")}")
            contentType(ContentType.Application.Json)
            setBody("""{"version":1}""")
        }
        assertEquals(HttpStatusCode.Conflict, unknown.status)
        assertTrue("booking_not_found" in unknown.bodyAsText())
    }

    @Test
    fun `schedule reads need the manager role at the branch, the staff role is refused`() = app {
        assign("desk", f.branchId, "staff")
        assign("boss", f.branchId, "manager")
        val path = "/staff/branches/${f.branchId}/closures?from=2030-01-01T00:00:00Z&to=2030-02-01T00:00:00Z"
        val refused = client.get(path) { header(HttpHeaders.Authorization, "Bearer ${staffIdp.token("desk")}") }
        assertEquals(HttpStatusCode.Forbidden, refused.status)
        assertTrue("forbidden_schedule_read" in refused.bodyAsText())
        val allowed = client.get(path) { header(HttpHeaders.Authorization, "Bearer ${staffIdp.token("boss")}") }
        assertEquals(HttpStatusCode.OK, allowed.status)
    }

    @Test
    fun `a token without a staff role is 403 even with an assignment`() = app {
        assign("norole", f.branchId, "manager")
        assertEquals(HttpStatusCode.Forbidden, cancel(staffIdp.token("norole", roles = emptyList())).status)
    }

    @Test
    fun `assigned staff reach the calendar and cancel, using the booking's own branch`() = app {
        assign("desk", f.branchId, "staff")
        val token = staffIdp.token("desk")
        val calendar = client.get("/staff/branches/${f.branchId}/calendar?day=$TUESDAY") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, calendar.status)
        val other = client.get("/staff/branches/${elsewhere.branchId}/calendar?day=$TUESDAY") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.Forbidden, other.status)
        assertEquals(HttpStatusCode.Conflict, cancel(token, version = 99).status)
        assertEquals(HttpStatusCode.OK, cancel(token).status)
    }

    @Test
    fun `only a manager changes the schedule`() = app {
        assign("clerk", f.branchId, "staff")
        assign("boss", f.branchId, "manager")
        suspend fun put(subject: String) = client.put("/staff/branches/${f.branchId}/opening-hours/1") {
            header(HttpHeaders.Authorization, "Bearer ${staffIdp.token(subject, roles = listOf("staff", "manager"))}")
            contentType(ContentType.Application.Json)
            setBody("""{"open":"08:00","close":"18:00"}""")
        }
        assertEquals(HttpStatusCode.Forbidden, put("clerk").status)
        assertEquals(HttpStatusCode.NoContent, put("boss").status)
    }

    @Test
    fun `staff me lists today's assignments and needs a staff token`() = app {
        assign("me-user", f.branchId, "staff")
        assign("me-user", elsewhere.branchId, "manager")
        assign("me-user", elsewhere.branchId, "staff", from = "2020-01-01", to = "2020-12-31")
        assertEquals(HttpStatusCode.Unauthorized, client.get("/staff/me").status)
        val res = client.get("/staff/me") { header(HttpHeaders.Authorization, "Bearer ${staffIdp.token("me-user")}") }
        assertEquals(HttpStatusCode.OK, res.status)
        val got = Json.parseToJsonElement(res.bodyAsText()).jsonObject["items"]!!.jsonArray.map {
            val branch = it.jsonObject["branchId"]!!.jsonPrimitive.content.let { id -> BranchId(UUID.fromString(id)) }
            branch to it.jsonObject["role"]!!.jsonPrimitive.content
        }
        assertEquals(setOf(f.branchId to "staff", elsewhere.branchId to "manager"), got.toSet())
    }
}
