package booking

import booking.models.AdvisorId
import booking.models.AppointmentTypeId
import booking.models.Booking
import booking.models.BookingId
import booking.models.BranchId
import booking.modules.booking.domain.ReassignService
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.domain.models.ShiftKind
import booking.modules.booking.domain.models.Span
import booking.modules.booking.domain.models.ConfirmRequest
import booking.modules.booking.outbound.events.BookingEventPublisher
import booking.modules.booking.outbound.events.BranchNotificationSource
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.LockMode
import booking.modules.booking.outbound.persistence.addShift
import booking.modules.booking.outbound.persistence.applyOnce
import booking.modules.booking.outbound.persistence.grantSkill
import booking.modules.booking.outbound.persistence.inBranchTx
import booking.modules.booking.outbound.persistence.inTx
import booking.modules.booking.outbound.persistence.putOpeningHours
import booking.modules.booking.outbound.persistence.removeShift
import booking.modules.booking.outbound.persistence.revokeSkill
import booking.modules.booking.outbound.persistence.setActive
import booking.platform.infrastructure.auth.AuthSetup
import booking.platform.infrastructure.auth.jwks
import booking.platform.infrastructure.ktor.module
import booking.platform.infrastructure.persistence.Db
import booking.platform.infrastructure.persistence.columns.tstzrange
import booking.platform.infrastructure.persistence.migrate
import booking.support.*
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.sun.net.httpserver.HttpServer
import com.trendyol.stove.http.http
import com.trendyol.stove.system.stove
import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.aroundEachTest
import de.infix.testBalloon.framework.core.testScope
import de.infix.testBalloon.framework.core.testSuite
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
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.io.File
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.sql.SQLException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64
import java.util.Date
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.postgresql.PGConnection
import za.skadush.framework.models.ModulithException

private val METHODS = setOf("get", "post", "put", "delete", "patch")

// the 20 declared operations plus the health probe and this document
private const val DOCUMENTED_ROUTES = 22

private fun operationId(operation: JsonObject): String = operation["operationId"]!!.jsonPrimitive.content

private val ALGORITHM = Algorithm.HMAC256("test-secret")

private fun token(issuer: String, subject: String): String =
    JWT.create().withIssuer(issuer).withSubject(subject).withClaim("email", "$subject@example.com")
        .withArrayClaim("roles", arrayOf("staff", "manager")).sign(ALGORITHM)

private val customerAuth: AuthSetup = { verifier(JWT.require(ALGORITHM).withIssuer("customer").build()) }
private val staffAuth: AuthSetup = { verifier(JWT.require(ALGORITHM).withIssuer("staff").build()) }

private const val KEY_BITS = 2048
private const val HOUR_MILLIS = 3_600_000L
private const val AUDIENCE = "booking"

/** An RSA key and the JWKS document that publishes it. */
private class Issuer(val name: String, private val kid: String = "k1") {
    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(KEY_BITS) }.generateKeyPair()

    private fun b64(n: BigInteger) = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(n.toByteArray().dropWhile { it == 0.toByte() }.toByteArray())

    val jwks: String = (pair.public as RSAPublicKey).let {
        """{"keys":[{"kty":"RSA","kid":"$kid","use":"sig","alg":"RS256",""" +
            """"n":"${b64(it.modulus)}","e":"${b64(it.publicExponent)}"}]}"""
    }

    fun token(
        subject: String,
        roles: List<String> = listOf("staff"),
        expiresInMillis: Long = HOUR_MILLIS,
        audience: String = AUDIENCE,
    ): String =
        JWT.create().withKeyId(kid).withIssuer(name).withAudience(audience).withSubject(subject)
            .withClaim("email", "$subject@example.com")
            .withArrayClaim("roles", roles.toTypedArray())
            .withExpiresAt(Date(System.currentTimeMillis() + expiresInMillis))
            .sign(Algorithm.RSA256(null, pair.private as RSAPrivateKey))
}

private const val WAIT = 5000L
private const val QUIET = 700L
private const val POLL = 100L

private const val STORM = 40
private const val BURST = 25

private const val ROWS = 120

private const val EXCLUSION = "23P01"
private const val UNIQUE = "23505"

private class RoutesCases {
    private val db = TestDb.create()
    private val f = Fixture(db)
    private val customer = token("customer", "route-customer")
    private val staff = token("staff", "route-staff")

    init {
        db.exec(
            "INSERT INTO staff_assignment (staff_subject, branch_id, valid_from, valid_to, permission_set) " +
                "VALUES ('route-staff', ?, '2029-01-01', '2031-01-01', 'manager')",
            f.branchId,
        )
    }

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { module(testRoot(db, customerAuth = customerAuth, staffAuth = staffAuth)) }
        block()
    }

    fun `the picker lists free times and a confirm shows up in them`() = app {
        val f = Fixture(db) // own fixture: other tests book on the shared one
        val url = "/branches/${f.branchId}/free?type=${f.typeId}&${f.window(TUESDAY)}"
        val before = client.get(url) { header(HttpHeaders.Authorization, "Bearer $customer") }
        assertEquals(HttpStatusCode.OK, before.status)
        val body = Json.parseToJsonElement(before.bodyAsText()).jsonObject
        assertEquals(setOf("starts"), body.keys)
        val starts = body["starts"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(16, starts.size)
        assertEquals(f.at(TUESDAY, 9).toString(), starts.first())

        val confirm = client.post("/bookings") {
            header(HttpHeaders.Authorization, "Bearer $customer")
            contentType(ContentType.Application.Json)
            setBody("""{"branchId":"${f.branchId}","typeId":"${f.typeId}","start":"${f.at(TUESDAY, 9)}"}""")
        }
        assertEquals(HttpStatusCode.Created, confirm.status)
        val again = client.post("/bookings") {
            header(HttpHeaders.Authorization, "Bearer $customer")
            contentType(ContentType.Application.Json)
            setBody("""{"branchId":"${f.branchId}","typeId":"${f.typeId}","start":"${f.at(TUESDAY, 9)}"}""")
        }
        assertEquals(HttpStatusCode.Created, again.status)
        assertEquals(confirm.bodyAsText(), again.bodyAsText())

        val after = client.get(url) { header(HttpHeaders.Authorization, "Bearer $customer") }
        val left = Json.parseToJsonElement(after.bodyAsText()).jsonObject["starts"]!!.jsonArray
        assertEquals(15, left.size)
    }

    fun `a conflict answers 409 with nearby times as JSON`() = app {
        val f = Fixture(db)
        val other = token("customer", "other")
        suspend fun post(who: String) = client.post("/bookings") {
            header(HttpHeaders.Authorization, "Bearer $who")
            contentType(ContentType.Application.Json)
            setBody("""{"branchId":"${f.branchId}","typeId":"${f.typeId}","start":"${f.at(TUESDAY, 15)}"}""")
        }
        assertEquals(HttpStatusCode.Created, post(token("customer", "first")).status)
        val second = post(other)
        assertEquals(HttpStatusCode.Conflict, second.status)
        val json = Json.parseToJsonElement(second.bodyAsText()).jsonObject
        assertEquals("slot_taken", json["code"]!!.jsonPrimitive.content)
        assertTrue((json["nearby"] as JsonArray).isNotEmpty())
    }

    fun `tokens decide who may call what`() = app {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/types").status)
        val typesAsStaff = client.get("/types") { header(HttpHeaders.Authorization, "Bearer $staff") }
        assertEquals(HttpStatusCode.Forbidden, typesAsStaff.status)
        val typesAsCustomer = client.get("/types") { header(HttpHeaders.Authorization, "Bearer $customer") }
        assertEquals(HttpStatusCode.OK, typesAsCustomer.status)
        val hours = """[{"from":"${f.at(TUESDAY, 8)}","to":"${f.at(TUESDAY, 18)}"}]"""
        val asCustomer = client.put("/staff/branches/${f.branchId}/opening-hours") {
            header(HttpHeaders.Authorization, "Bearer $customer")
            contentType(ContentType.Application.Json)
            setBody(hours)
        }
        assertEquals(HttpStatusCode.Forbidden, asCustomer.status)
        val asStaff = client.put("/staff/branches/${f.branchId}/opening-hours") {
            header(HttpHeaders.Authorization, "Bearer $staff")
            contentType(ContentType.Application.Json)
            setBody(hours)
        }
        assertEquals(HttpStatusCode.NoContent, asStaff.status)
        val sql = "SELECT count(*) FROM opening_hours WHERE branch_id = ? AND lower(period) = ?::timestamptz"
        assertEquals(1, db.count(sql, f.branchId, f.at(TUESDAY, 8).toString()))
    }

    fun `branches are listed by skill, ten at a time`() = app {
        val seeded = db.read { c ->
            c.query("SELECT id FROM skill WHERE name = 'Mortgage'") { it.getObject(1, UUID::class.java) }.single()
        }
        val page = client.get("/branches?skill=$seeded") { header(HttpHeaders.Authorization, "Bearer $customer") }
        val items = Json.parseToJsonElement(page.bodyAsText()).jsonObject["items"]!!.jsonArray
        assertEquals(10, items.size)
    }

    private fun items(body: String): JsonArray = Json.parseToJsonElement(body).jsonObject["items"]!!.jsonArray

    private fun bearer(subject: String) = token("staff", subject)

    private suspend fun ApplicationTestBuilder.putJson(url: String, body: String, subject: String = "route-staff") =
        client.put(url) {
            header(HttpHeaders.Authorization, "Bearer ${bearer(subject)}")
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    fun `changing opening hours displaces a booking that falls outside them`() = app {
        val g = Fixture(db)
        db.exec(
            "INSERT INTO staff_assignment (staff_subject, branch_id, valid_from, valid_to, permission_set) " +
                "VALUES ('route-staff', ?, '2029-01-01', '2031-01-01', 'manager')",
            g.branchId,
        )
        val view = db.confirm(CLOCK, caller(), ConfirmRequest(g.branchId, g.typeId, g.at(TUESDAY, 10)))
        val res = putJson(
            "/staff/branches/${g.branchId}/opening-hours",
            """[{"from":"${g.at(TUESDAY, 9)}","to":"${g.at(TUESDAY, 9, 30)}"},""" +
                """{"from":"${g.at(TUESDAY, 13)}","to":"${g.at(TUESDAY, 17)}"}]""",
        )
        assertEquals(HttpStatusCode.NoContent, res.status)
        val moved = db.count(
            "SELECT count(*) FROM outbox WHERE booking_id = ? AND event IN ('RESCHEDULED', 'CANCELLED')", view.id,
        )
        assertEquals(1, moved)
        val stillAtTen = db.count(
            "SELECT count(*) FROM booking WHERE id = ? AND status = 'CONFIRMED' AND lower(period) = ?::timestamptz",
            view.id, g.at(TUESDAY, 10).toString(),
        )
        assertEquals(0, stillAtTen)
    }

    fun `a span PUT replaces only the spans inside its window`() = app {
        val g = Fixture(db)
        db.exec(
            "INSERT INTO staff_assignment (staff_subject, branch_id, valid_from, valid_to, permission_set) " +
                "VALUES ('route-staff', ?, '2029-01-01', '2031-01-01', 'manager')",
            g.branchId,
        )
        val put = putJson(
            "/staff/branches/${g.branchId}/opening-hours",
            """[{"from":"${g.at(TUESDAY, 10)}","to":"${g.at(TUESDAY, 12)}"},""" +
                """{"from":"${g.at(TUESDAY, 13)}","to":"${g.at(TUESDAY, 15)}"}]""",
        )
        assertEquals(HttpStatusCode.NoContent, put.status)
        val read = client.get("/staff/branches/${g.branchId}/opening-hours?${g.window(TUESDAY)}") {
            header(HttpHeaders.Authorization, "Bearer ${bearer("route-staff")}")
        }
        val spans = items(read.bodyAsText()).map {
            it.jsonObject["from"]!!.jsonPrimitive.content to it.jsonObject["to"]!!.jsonPrimitive.content
        }
        val expected = listOf(9 to 10, 10 to 12, 13 to 15, 15 to 17).map { (a, b) ->
            g.at(TUESDAY, a).toString() to g.at(TUESDAY, b).toString()
        }
        assertEquals(expected, spans)
        val untouched = "SELECT count(*) FROM opening_hours WHERE branch_id = ? AND lower(period) = ?::timestamptz"
        assertEquals(1, db.count(untouched, g.branchId, g.at(TUESDAY.plusDays(1), 9).toString()))
    }

    fun `a body with overlapping or empty spans is 400 and changes nothing`() = app {
        val g = Fixture(db)
        db.exec(
            "INSERT INTO staff_assignment (staff_subject, branch_id, valid_from, valid_to, permission_set) " +
                "VALUES ('route-staff', ?, '2029-01-01', '2031-01-01', 'manager')",
            g.branchId,
        )
        fun span(from: Int, to: Int) = """{"from":"${g.at(TUESDAY, from)}","to":"${g.at(TUESDAY, to)}"}"""
        val bodies = listOf("[${span(9, 11)},${span(10, 12)}]", "[${span(11, 9)}]", "[${span(9, 9)}]", "[]")
        for (body in bodies) {
            val res = putJson("/staff/branches/${g.branchId}/opening-hours", body)
            assertEquals(HttpStatusCode.BadRequest, res.status, body)
            val code = Json.parseToJsonElement(res.bodyAsText()).jsonObject["code"]!!.jsonPrimitive.content
            assertEquals("invalid_request", code, body)
        }
        val nine = "SELECT count(*) FROM opening_hours WHERE branch_id = ? AND lower(period) = ?::timestamptz"
        assertEquals(1, db.count(nine, g.branchId, g.at(TUESDAY, 9).toString()))
    }

    fun `a free-times window needs from before to and at most 31 days`() = app {
        val base = "/branches/${f.branchId}/free?type=${f.typeId}"
        suspend fun status(query: String) =
            client.get("$base&$query") { header(HttpHeaders.Authorization, "Bearer $customer") }.status
        assertEquals(HttpStatusCode.BadRequest, status("from=${f.at(TUESDAY, 9)}&to=${f.at(TUESDAY, 9)}"))
        assertEquals(HttpStatusCode.BadRequest, status("from=${f.at(TUESDAY, 0)}&to=${f.at(TUESDAY.plusDays(32), 0)}"))
        assertEquals(HttpStatusCode.OK, status("from=${f.at(TUESDAY, 0)}&to=${f.at(TUESDAY.plusDays(31), 0)}"))
    }

    fun `malformed JSON is 400 invalid_request`() = app {
        val res = client.post("/bookings") {
            header(HttpHeaders.Authorization, "Bearer $customer")
            contentType(ContentType.Application.Json)
            setBody("{not json")
        }
        assertEquals(HttpStatusCode.BadRequest, res.status)
        val code = Json.parseToJsonElement(res.bodyAsText()).jsonObject["code"]!!.jsonPrimitive.content
        assertEquals("invalid_request", code)
    }

    fun `an unknown skill id is 409, not a server error`() = app {
        val res = putJson("/staff/branches/${f.branchId}/advisors/${f.advisorId}/skills/${UUID.randomUUID()}", "{}")
        assertEquals(HttpStatusCode.Conflict, res.status)
        val code = Json.parseToJsonElement(res.bodyAsText()).jsonObject["code"]!!.jsonPrimitive.content
        assertEquals("unknown_reference", code)
    }

    fun `a manager reads opening hours, advisors and shifts, and a clerk gets 403`() = app {
        val g = Fixture(db)
        db.exec(
            "INSERT INTO staff_assignment (staff_subject, branch_id, valid_from, valid_to, permission_set) " +
                "VALUES ('read-boss', ?, '2029-01-01', '2031-01-01', 'manager'), " +
                "('read-clerk', ?, '2029-01-01', '2031-01-01', 'staff')",
            g.branchId, g.branchId,
        )
        g.lunchGap(TUESDAY)
        val window = g.window(TUESDAY)
        val base = "/staff/branches/${g.branchId}"
        suspend fun get(path: String, who: String) =
            client.get(path) { header(HttpHeaders.Authorization, "Bearer ${bearer(who)}") }

        val hours = get("$base/opening-hours?$window", "read-boss")
        assertEquals(HttpStatusCode.OK, hours.status)
        val spans = items(hours.bodyAsText()).map { it.jsonObject["from"]!!.jsonPrimitive.content }
        assertEquals(listOf(g.at(TUESDAY, 9).toString(), g.at(TUESDAY, 13).toString()), spans)

        val advisors = items(get("$base/advisors", "read-boss").bodyAsText()).single().jsonObject
        assertEquals(g.advisorId.value, advisors["id"]!!.jsonPrimitive.content.let(UUID::fromString))
        val skills = advisors["skills"]!!.jsonArray.map { it.jsonPrimitive.content.let(UUID::fromString) }
        assertEquals(listOf(g.skillId.value), skills)

        val shifts = get("$base/advisors/${g.advisorId}/shifts?$window", "read-boss")
        assertEquals(HttpStatusCode.OK, shifts.status)
        val kind = items(shifts.bodyAsText()).single().jsonObject["kind"]!!
        assertEquals("SHIFT", kind.jsonPrimitive.content)

        val paths = listOf(
            "$base/opening-hours?$window", "$base/advisors", "$base/advisors/${g.advisorId}/shifts?$window",
        )
        for (path in paths) {
            assertEquals(HttpStatusCode.Forbidden, get(path, "read-clerk").status, path)
        }
    }
}

private class AuthCases {
    private val db = TestDb.create()
    private val customerIdp = Issuer("https://customers.test")
    private val staffIdp = Issuer("https://entra.test", kid = "staff")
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

    fun stop() = jwksServer.stop(0)

    private fun assign(
        subject: String,
        branchId: BranchId,
        permissionSet: String,
        from: String = "2029-01-01",
        to: String = "2031-01-01",
    ) {
        db.exec(
            "INSERT INTO staff_assignment (staff_subject, branch_id, valid_from, valid_to, permission_set) " +
                "VALUES (?, ?, ?::date, ?::date, ?)",
            subject, branchId, from, to, permissionSet,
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

    fun `no token is 401, a token of the wrong kind is 403`() = app {
        assertEquals(HttpStatusCode.Unauthorized, cancel(null).status)
        assertEquals(HttpStatusCode.Forbidden, cancel(customerIdp.token("someone")).status)
        assertEquals(HttpStatusCode.Unauthorized, cancel(staffIdp.token("late", expiresInMillis = -HOUR_MILLIS)).status)
        val asStaff = client.get("/types") { header(HttpHeaders.Authorization, "Bearer ${staffIdp.token("s")}") }
        assertEquals(HttpStatusCode.Forbidden, asStaff.status)
    }

    fun `a token for another audience is 401`() = app {
        assign("wrong-aud", f.branchId, "staff")
        assertEquals(HttpStatusCode.Unauthorized, cancel(staffIdp.token("wrong-aud", audience = "someone-else")).status)
        assertEquals(HttpStatusCode.Conflict, cancel(staffIdp.token("wrong-aud"), version = 99).status)
    }

    fun `staff without an assignment, or with one for another branch, get 403`() = app {
        assertEquals(HttpStatusCode.Forbidden, cancel(staffIdp.token("nobody")).status)
        assign("far-away", elsewhere.branchId, "manager")
        assertEquals(HttpStatusCode.Forbidden, cancel(staffIdp.token("far-away")).status)
    }

    fun `an expired or not yet valid assignment is 403`() = app {
        assign("expired", f.branchId, "staff", from = "2020-01-01", to = "2029-12-31")
        assign("future", f.branchId, "staff", from = "2030-01-02", to = "2031-01-01")
        assertEquals(HttpStatusCode.Forbidden, cancel(staffIdp.token("expired")).status)
        assertEquals(HttpStatusCode.Forbidden, cancel(staffIdp.token("future")).status)
    }

    fun `staff with no assignment get 409 booking_not_found on an unk`() = app {
        val unknown = client.post("/staff/bookings/${UUID.randomUUID()}/cancel") {
            header(HttpHeaders.Authorization, "Bearer ${staffIdp.token("nobody")}")
            contentType(ContentType.Application.Json)
            setBody("""{"version":1}""")
        }
        assertEquals(HttpStatusCode.Conflict, unknown.status)
        assertTrue("booking_not_found" in unknown.bodyAsText())
    }

    fun `schedule reads need the manager permission set at the branch, the staff one is refused`() = app {
        assign("desk", f.branchId, "staff")
        assign("boss", f.branchId, "manager")
        val path = "/staff/branches/${f.branchId}/opening-hours?from=2030-01-01T00:00:00Z&to=2030-02-01T00:00:00Z"
        val refused = client.get(path) { header(HttpHeaders.Authorization, "Bearer ${staffIdp.token("desk")}") }
        assertEquals(HttpStatusCode.Forbidden, refused.status)
        assertTrue("forbidden_schedule_read" in refused.bodyAsText())
        val allowed = client.get(path) { header(HttpHeaders.Authorization, "Bearer ${staffIdp.token("boss")}") }
        assertEquals(HttpStatusCode.OK, allowed.status)
    }

    fun `a token without a staff permission set is 403 even with an assignment`() = app {
        assign("nosets", f.branchId, "manager")
        assertEquals(HttpStatusCode.Forbidden, cancel(staffIdp.token("nosets", roles = emptyList())).status)
    }

    fun `assigned staff reach the calendar and cancel, using the booking's own branch`() = app {
        assign("desk", f.branchId, "staff")
        val token = staffIdp.token("desk")
        val calendar = client.get("/staff/branches/${f.branchId}/calendar?${f.window(TUESDAY)}") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.OK, calendar.status)
        val other = client.get("/staff/branches/${elsewhere.branchId}/calendar?${f.window(TUESDAY)}") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        assertEquals(HttpStatusCode.Forbidden, other.status)
        assertEquals(HttpStatusCode.Conflict, cancel(token, version = 99).status)
        assertEquals(HttpStatusCode.OK, cancel(token).status)
    }

    fun `only a manager changes the schedule`() = app {
        assign("clerk", f.branchId, "staff")
        assign("boss", f.branchId, "manager")
        suspend fun put(subject: String) = client.put("/staff/branches/${f.branchId}/opening-hours") {
            header(HttpHeaders.Authorization, "Bearer ${staffIdp.token(subject, roles = listOf("staff", "manager"))}")
            contentType(ContentType.Application.Json)
            setBody("""[{"from":"${f.at(TUESDAY, 8)}","to":"${f.at(TUESDAY, 18)}"}]""")
        }
        assertEquals(HttpStatusCode.Forbidden, put("clerk").status)
        assertEquals(HttpStatusCode.NoContent, put("boss").status)
    }

    fun `staff me lists today's assignments and needs a staff token`() = app {
        assign("me-user", f.branchId, "staff")
        assign("me-user", elsewhere.branchId, "manager")
        assign("me-user", elsewhere.branchId, "staff", from = "2020-01-01", to = "2020-12-31")
        assertEquals(HttpStatusCode.Unauthorized, client.get("/staff/me").status)
        val res = client.get("/staff/me") { header(HttpHeaders.Authorization, "Bearer ${staffIdp.token("me-user")}") }
        assertEquals(HttpStatusCode.OK, res.status)
        val got = Json.parseToJsonElement(res.bodyAsText()).jsonObject["items"]!!.jsonArray.map {
            val branch = it.jsonObject["branchId"]!!.jsonPrimitive.content.let { id -> BranchId(UUID.fromString(id)) }
            branch to it.jsonObject["permissionSet"]!!.jsonPrimitive.content
        }
        assertEquals(setOf(f.branchId to "staff", elsewhere.branchId to "manager"), got.toSet())
    }

    // The customer key set has no key "staff": before the fix every staff call refetched it, and past the key set's
    // rate limit the lookup failed as a 500.
    fun `a burst of staff calls never meets the customer key set, and customers still sign in`() = app {
        assign("burst-user", f.branchId, "staff")
        val staffToken = staffIdp.token("burst-user")
        repeat(BURST) {
            val res = client.get("/staff/me") { header(HttpHeaders.Authorization, "Bearer $staffToken") }
            assertEquals(HttpStatusCode.OK, res.status)
        }
        val customer = client.get("/types") { header(HttpHeaders.Authorization, "Bearer ${customerIdp.token("c")}") }
        assertEquals(HttpStatusCode.OK, customer.status)
        val garbage = client.get("/staff/me") { header(HttpHeaders.Authorization, "Bearer not-a-jwt") }
        assertEquals(HttpStatusCode.Unauthorized, garbage.status)
    }
}

private class SseCases {
    private val db = TestDb.create()
    private val f = Fixture(db)

    private fun BranchNotificationSource.ready(): BranchNotificationSource {
        val deadline = System.currentTimeMillis() + 10_000
        while (!listening && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertTrue(listening, "LISTEN connection did not open")
        return this
    }

    private fun confirm(n: Int, hour: Int) =
        db.confirm(CLOCK, caller(n), ConfirmRequest(f.branchId, f.typeId, f.at(TUESDAY, hour)))

    fun `an event arrives only after commit and none on rollback`() = runBlocking<Unit> {
        testRoot(db).booking.branchNotifications.ready().use { events ->
            val flow = events.events(f.branchId)
            val rolledBack = async(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
                withTimeoutOrNull(QUIET) { flow.first { "-7" in it } }
            }
            val failure = runCatching {
                db.ds.connection.use { c ->
                    c.autoCommit = false
                    c.query("SELECT pg_notify(?, ?)", "branch_${f.branchId}", """{"bookingId":-7}""") {
                        it.getString(1)
                    }
                    error("boom")
                }
            }
            assertTrue(failure.isFailure)
            assertNull(rolledBack.await())

            val open = db.ds.connection
            open.autoCommit = false
            val early = async(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
                withTimeoutOrNull(QUIET) { flow.first { "-8" in it } }
            }
            val late = async(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
                withTimeoutOrNull(WAIT) { flow.first { "-8" in it } }
            }
            open.query("SELECT pg_notify(?, ?)", "branch_${f.branchId}", """{"bookingId":-8}""") { it.getString(1) }
            assertNull(early.await(), "event delivered before commit")
            open.commit()
            open.close()
            assertNotNull(late.await())
        }
    }

    fun `two Ktor instances both deliver a confirm`() = runBlocking<Unit> {
        testRoot(db).booking.branchNotifications.ready().use { one ->
            testRoot(db).booking.branchNotifications.ready().use { two ->
                val a = async(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
                    withTimeout(WAIT) { one.events(f.branchId).first { "CONFIRMED" in it } }
                }
                val b = async(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
                    withTimeout(WAIT) { two.events(f.branchId).first { "CONFIRMED" in it } }
                }
                val view = confirm(1, 10)
                assertTrue("\"bookingId\":\"${view.id}\"" in a.await())
                assertEquals(a.await(), b.await())
            }
        }
    }

    // A real Netty server and the JDK client: the test host cannot model a client that disconnects from a stream.
    fun `a staff stream over HTTP receives the change`() {
        val g = Fixture(db)
        db.exec(
            "INSERT INTO staff_assignment (staff_subject, branch_id, valid_from, valid_to, permission_set) " +
                "VALUES ('sse-staff', ?, '2029-01-01', '2031-01-01', 'staff')",
            g.branchId,
        )
        val alg = Algorithm.HMAC256("sse-secret")
        val token = JWT.create().withIssuer("staff").withSubject("sse-staff")
            .withArrayClaim("roles", arrayOf("staff")).sign(alg)
        val server = embeddedServer(Netty, port = 0) {
            module(
                testRoot(
                    db,
                    customerAuth = { verifier(JWT.require(alg).withIssuer("customer").build()) },
                    staffAuth = { verifier(JWT.require(alg).withIssuer("staff").build()) },
                ),
            )
        }.start(wait = false)
        val http = HttpClient.newHttpClient()
        try {
            val port = runBlocking { server.engine.resolvedConnectors().first().port }
            val request = HttpRequest.newBuilder(URI("http://127.0.0.1:$port/staff/branches/${g.branchId}/events"))
                .header("Authorization", "Bearer $token").build()
            val response = http.send(request, BodyHandlers.ofLines())
            assertEquals(200, response.statusCode())
            val lines = CopyOnWriteArrayList<String>()
            thread(isDaemon = true) { response.body().forEach { lines.add(it) } }
            fun seen(text: String) = lines.any { text in it }
            fun await(text: String, nudge: () -> Unit = {}) {
                val deadline = System.currentTimeMillis() + WAIT
                while (!seen(text) && System.currentTimeMillis() < deadline) {
                    nudge()
                    Thread.sleep(POLL)
                }
                assertTrue(seen(text), "no '$text' in $lines")
            }
            // Pings prove the server's LISTEN connection is up before the real change is made.
            await("PING") { db.count("SELECT 1 FROM pg_notify(?, ?)", "branch_${g.branchId}", """{"event":"PING"}""") }
            val view = db.confirm(CLOCK, caller(5), ConfirmRequest(g.branchId, g.typeId, g.at(TUESDAY, 10)))
            await("\"bookingId\":\"${view.id}\"")
            assertTrue(lines.first { "bookingId" in it }.startsWith("data:"))
            response.body().close()
        } finally {
            server.stop(0, 0)
        }
    }
}

private class ConfirmCases {
    private val db = TestDb.create()
    private val pool = Executors.newFixedThreadPool(STORM)

    fun stop() {
        pool.shutdownNow()
    }

    private fun Db.book(f: Fixture, who: TestCaller, start: Instant, typeId: AppointmentTypeId = f.typeId) =
        confirm(CLOCK, who, ConfirmRequest(f.branchId, typeId, start))

    private fun refused(status: HttpStatusCode, code: String, block: () -> Unit): ModulithException {
        val e = assertFailsWith<ModulithException> { block() }
        assertEquals(status, e.statusCode)
        assertEquals(code, e.errorCode)
        return e
    }

    private fun nearby(e: ModulithException): List<String> =
        (Json.parseToJsonElement(e.metadata.getValue("body.nearby")) as JsonArray).map { (it as JsonPrimitive).content }

    fun `confirm creates the booking with its outbox and audit rows`() {
        val f = Fixture(db)
        val view = db.book(f, caller(), f.at(TUESDAY, 10))
        assertEquals("CONFIRMED", view.status)
        assertEquals(f.advisorId, view.advisorId)
        assertEquals(f.at(TUESDAY, 10).toString(), view.start)
        assertEquals(f.at(TUESDAY, 10, 30).toString(), view.end)
        val day = localDates(view.id)
        assertEquals(listOf("$TUESDAY"), day)
        assertEquals(1, db.count("SELECT count(*) FROM booking WHERE branch_id = ?", f.branchId))
        assertEquals(1, db.count("SELECT count(*) FROM outbox WHERE booking_id = ? AND event = 'CONFIRMED'", view.id))
        assertEquals(1, db.count("SELECT count(*) FROM audit WHERE booking_id = ?", view.id))
    }

    fun `rules are refused with 422 and a reason`() {
        val f = Fixture(db)
        f.lunchGap(TUESDAY)
        val unprocessable = HttpStatusCode.Conflict
        refused(unprocessable, "too_soon") { db.book(f, caller(), NOW.plusSeconds(60)) }
        refused(unprocessable, "too_far") { db.book(f, caller(), f.at(TUESDAY.plusDays(60), 10)) }
        refused(unprocessable, "outside_hours") { db.book(f, caller(), f.at(TUESDAY, 8)) }
        refused(unprocessable, "not_on_grid") { db.book(f, caller(), f.at(TUESDAY, 10, 15)) }
        refused(unprocessable, "outside_hours") { db.book(f, caller(), f.at(TUESDAY, 12)) }
        val unknown = AppointmentTypeId(UUID.randomUUID())
        refused(unprocessable, "unknown_type") { db.book(f, caller(), f.at(TUESDAY, 10), typeId = unknown) }
        assertEquals(0, db.count("SELECT count(*) FROM booking WHERE branch_id = ?", f.branchId))
    }

    fun `a taken slot is 409 with nearby free times`() {
        val f = Fixture(db)
        db.book(f, caller(), f.at(TUESDAY, 10))
        val e = refused(HttpStatusCode.Conflict, "slot_taken") { db.book(f, caller(1), f.at(TUESDAY, 10)) }
        val near = nearby(e)
        assertTrue(f.at(TUESDAY, 9, 30).toString() in near && f.at(TUESDAY, 10, 30).toString() in near, "$near")
        assertTrue(f.at(TUESDAY, 10).toString() !in near)
    }

    fun `an advisor on leave or without the skill gives 409`() {
        val f = Fixture(db)
        f.shift(f.advisorId, f.at(TUESDAY, 11), f.at(TUESDAY, 12), "LEAVE")
        refused(HttpStatusCode.Conflict, "slot_taken") { db.book(f, caller(), f.at(TUESDAY, 11)) }
        db.exec("DELETE FROM advisor_skill WHERE advisor_id = ?", f.advisorId)
        refused(HttpStatusCode.Conflict, "slot_taken") { db.book(f, caller(), f.at(TUESDAY, 10)) }
    }

    fun `a second slot the same day is refused and a replay returns the first booking`() {
        val f = Fixture(db)
        val who = caller()
        val first = db.book(f, who, f.at(TUESDAY, 10))
        val replay = db.book(f, who, f.at(TUESDAY, 10))
        assertEquals(first.id, replay.id)
        assertEquals(first.advisorId, replay.advisorId)
        assertEquals(first.start, replay.start)
        assertEquals(first.end, replay.end)
        assertEquals(first.status, replay.status)
        assertEquals(first.version, replay.version)
        refused(HttpStatusCode.Conflict, "one_booking_per_day") { db.book(f, who, f.at(TUESDAY, 11)) }
        refused(HttpStatusCode.Conflict, "one_booking_per_day") { db.book(f, who, f.at(TUESDAY, 10), f.type60Id) }
        assertEquals(1, db.count("SELECT count(*) FROM booking WHERE branch_id = ?", f.branchId))
        assertEquals(1, db.count("SELECT count(*) FROM outbox WHERE booking_id = ?", first.id))
    }

    fun `a refused confirm leaves no rows and no notification`() {
        val f = Fixture(db)
        val who = caller()
        db.ds.connection.use { listener ->
            listener.createStatement().use { it.execute("LISTEN \"branch_${f.branchId}\"") }
            val pg = listener.unwrap(PGConnection::class.java)
            refused(HttpStatusCode.Conflict, "outside_hours") { db.book(f, who, f.at(TUESDAY, 8)) }
            assertEquals(0, db.count("SELECT count(*) FROM customer WHERE external_subject = ?", who.subject))
            assertEquals(0, (pg.getNotifications(500) ?: emptyArray()).size)
            val view = db.book(f, who, f.at(TUESDAY, 10))
            val got = pg.getNotifications(5000) ?: emptyArray()
            assertEquals(1, got.size)
            assertTrue("\"bookingId\":\"${view.id}\"" in got.first().parameter, got.first().parameter)
            listener.createStatement().use { it.execute("UNLISTEN *") }
        }
    }

    fun `a confirm waits for an opening-hours change and then sees it`() {
        val f = Fixture(db)
        val slot = f.at(TUESDAY, 10)
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val change = pool.submit {
            db.inBranchTx(f.branchId, LockMode.EXCLUSIVE) {
                putOpeningHours(listOf(Span(f.at(TUESDAY, 9), slot), Span(slot.plusSeconds(1800), f.at(TUESDAY, 17))))
                held.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        assertTrue(held.await(5, TimeUnit.SECONDS))
        val confirm = pool.submit<ModulithException> {
            assertFailsWith<ModulithException> { db.book(f, caller(), slot) }
        }
        Thread.sleep(300)
        assertTrue(!confirm.isDone, "confirm did not wait for the opening-hours change")
        release.countDown()
        change.get(5, TimeUnit.SECONDS)
        assertEquals("outside_hours", confirm.get(5, TimeUnit.SECONDS).errorCode)
    }

    private fun localDates(id: BookingId): List<String> =
        db.read { c -> c.query("SELECT local_date::text FROM booking WHERE id = ?", id) { it.getString(1) } }

    fun `free times on a London clock-change day come back as the right UTC instants`() {
        val f = Fixture(db)
        val day = LocalDate.of(2026, 3, 29)
        f.openSpans(day, f.at(day, 9) to f.at(day, 17))
        f.shift(f.advisorId, f.at(day, 9), f.at(day, 17), "SHIFT")
        val clock = Clock.fixed(Instant.parse("2026-03-01T00:00:00Z"), ZoneOffset.UTC)
        val window = Span(f.at(day, 0), f.at(day.plusDays(1), 0))
        val free = runBlocking {
            testRoot(db, clock).booking.availability.freeTimes(caller().ctx, f.branchId, f.typeId, window)
        }
        assertEquals(16, free.starts.size)
        assertEquals(Instant.parse("2026-03-29T08:00:00Z"), free.starts.first())
        assertEquals(Instant.parse("2026-03-29T15:30:00Z"), free.starts.last())
    }

    fun `one booking per branch day follows local midnight, not the UTC day`() {
        val f = Fixture(db, "Europe/Berlin")
        val late = f.at(TUESDAY, 23, 30)
        val after = f.at(TUESDAY.plusDays(1), 0)
        f.openSpans(TUESDAY, f.at(TUESDAY, 22) to f.at(TUESDAY.plusDays(1), 2))
        f.shift(f.advisorId, f.at(TUESDAY, 22), f.at(TUESDAY.plusDays(1), 2), "SHIFT")
        val who = caller()
        val first = db.book(f, who, late)
        val second = db.book(f, who, after)
        assertEquals(listOf("$TUESDAY"), localDates(first.id))
        assertEquals(listOf("${TUESDAY.plusDays(1)}"), localDates(second.id))
        refused(HttpStatusCode.Conflict, "one_booking_per_day") { db.book(f, who, f.at(TUESDAY, 22)) }
        refused(HttpStatusCode.Conflict, "one_booking_per_day") { db.book(f, who, f.at(TUESDAY.plusDays(1), 1)) }
    }

    fun `many customers racing for one advisor and time give exactly one booking`() {
        val f = Fixture(db)
        val slot = f.at(TUESDAY, 10)
        val results = (1..STORM).map { n ->
            pool.submit<String> {
                try {
                    db.book(f, caller(n), slot).status
                } catch (e: ModulithException) {
                    e.errorCode
                }
            }
        }.map { it.get(30, TimeUnit.SECONDS) }
        assertEquals(1, results.count { it == "CONFIRMED" })
        assertEquals(STORM - 1, results.count { it == "slot_taken" })
        val queued = "SELECT count(*) FROM outbox o JOIN booking b ON b.id = o.booking_id WHERE b.branch_id = ?"
        assertEquals(1, db.count(queued, f.branchId))
    }

    fun `the same confirm sent in parallel makes one booking and every answer matches`() {
        val f = Fixture(db)
        val who = caller()
        val views = (1..5).map { pool.submit<Booking> { db.book(f, who, f.at(TUESDAY, 10)) } }
            .map { it.get(30, TimeUnit.SECONDS) }
        assertEquals(1, views.map { it.id }.toSet().size)
        assertEquals(1, db.count("SELECT count(*) FROM booking WHERE branch_id = ?", f.branchId))
    }

    fun `a free advisor is used when the first one is taken`() {
        val f = Fixture(db)
        val second = f.advisor()
        val a = db.book(f, caller(), f.at(TUESDAY, 10))
        val b = db.book(f, caller(1), f.at(TUESDAY, 10))
        assertEquals(setOf(f.advisorId, second), setOf(a.advisorId, b.advisorId))
        refused(HttpStatusCode.Conflict, "slot_taken") { db.book(f, caller(2), f.at(TUESDAY, 10)) }
    }
}

private class ChangeCases {
    private val db = TestDb.create()

    private fun book(f: Fixture, who: TestCaller, hour: Int, minute: Int = 0) =
        db.confirm(CLOCK, who, ConfirmRequest(f.branchId, f.typeId, f.at(TUESDAY, hour, minute)))

    private fun refused(status: HttpStatusCode, code: String, block: () -> Unit) {
        val e = assertFailsWith<ModulithException> { block() }
        assertEquals(status, e.statusCode)
        assertEquals(code, e.errorCode)
    }

    private fun events(id: BookingId, event: String) =
        db.count("SELECT count(*) FROM outbox WHERE booking_id = ? AND event = ?", id, event)

    fun `cancel frees the time, bumps the version and writes mail and audit once`() {
        val f = Fixture(db)
        val who = caller()
        val view = book(f, who, 10)
        val done = db.cancel(who.ctx, view.id, view.version)
        assertEquals("CANCELLED", done.status)
        assertEquals(2, done.version)
        assertEquals(1, events(view.id, "CANCELLED"))
        assertEquals(2, db.count("SELECT count(*) FROM audit WHERE booking_id = ?", view.id))
        assertEquals("CONFIRMED", book(f, caller(1), 10).status)
    }

    fun `a stale version fails and changes nothing`() {
        val f = Fixture(db)
        val who = caller()
        val view = book(f, who, 10)
        db.cancel(who.ctx, view.id, view.version)
        refused(HttpStatusCode.Conflict, "stale_version") { db.cancel(who.ctx, view.id, view.version) }
        val other = book(f, caller(2), 11)
        val clerk = f.staffHere("x")
        db.reschedule(clerk, CLOCK, other.id, other.version, f.at(TUESDAY, 12))
        refused(HttpStatusCode.Conflict, "stale_version") {
            db.reschedule(clerk, CLOCK, other.id, other.version, f.at(TUESDAY, 13))
        }
        assertEquals(1, events(view.id, "CANCELLED"))
        assertEquals(0, events(other.id, "CANCELLED"))
    }

    fun `a customer cannot touch another customer's booking, staff can`() {
        val f = Fixture(db)
        val view = book(f, caller(), 10)
        refused(HttpStatusCode.Conflict, "booking_not_found") { db.cancel(caller(9).ctx, view.id, view.version) }
        assertEquals("CANCELLED", db.cancel(f.staffHere(), view.id, view.version).status)
    }

    fun `reschedule moves the booking and mails once`() {
        val f = Fixture(db)
        val who = caller()
        val view = book(f, who, 10)
        val moved = db.reschedule(who.ctx, CLOCK, view.id, view.version, f.at(TUESDAY, 14))
        assertEquals(f.at(TUESDAY, 14).toString(), moved.start)
        assertEquals(f.at(TUESDAY, 14, 30).toString(), moved.end)
        assertEquals(2, moved.version)
        assertEquals(1, events(view.id, "RESCHEDULED"))
        assertEquals("CONFIRMED", book(f, caller(1), 10).status)
    }

    fun `reschedule to a taken time is 409 and to a time outside the hours is 409`() {
        val f = Fixture(db)
        f.lunchGap(TUESDAY)
        val view = book(f, caller(), 10)
        book(f, caller(1), 14)
        val clerk = f.staffHere()
        refused(HttpStatusCode.Conflict, "slot_taken") {
            db.reschedule(clerk, CLOCK, view.id, view.version, f.at(TUESDAY, 14))
        }
        refused(HttpStatusCode.Conflict, "outside_hours") {
            db.reschedule(clerk, CLOCK, view.id, view.version, f.at(TUESDAY, 12))
        }
        assertEquals(0, events(view.id, "RESCHEDULED"))
    }

    fun `completed and no-show keep the time, need a past booking and send no mail`() {
        val f = Fixture(db)
        val first = book(f, caller(), 10)
        val second = book(f, caller(1), 11)
        val clerk = f.staffHere()
        refused(HttpStatusCode.Conflict, "not_past") { db.finish(clerk, CLOCK, first.id, first.version, "COMPLETED") }
        val later = Clock.fixed(f.at(TUESDAY, 18), ZoneOffset.UTC)
        assertEquals("COMPLETED", db.finish(clerk, later, first.id, first.version, "COMPLETED").status)
        assertEquals("NO_SHOW", db.finish(clerk, later, second.id, second.version, "NO_SHOW").status)
        refused(HttpStatusCode.Conflict, "bad_status") { db.finish(clerk, later, second.id, 3, "CANCELLED") }
        refused(HttpStatusCode.Conflict, "stale_version") {
            db.finish(clerk, later, first.id, first.version, "NO_SHOW")
        }
        refused(HttpStatusCode.Conflict, "slot_taken") { book(f, caller(2), 10) }
        assertEquals(0, db.count("SELECT count(*) FROM outbox WHERE booking_id = ? AND event <> 'CONFIRMED'", first.id))
        assertEquals(2, db.count("SELECT count(*) FROM audit WHERE booking_id = ?", first.id))
    }
}

private class ReassignCases {
    private val db = TestDb.create()
    private val reassigner = ReassignService(CLOCK, BookingEventPublisher())

    private fun BranchTx.reconcile(advisor: AdvisorId? = null, within: Span? = null) =
        reassigner.reconcile(staff(), this, advisor, within)

    private fun book(f: Fixture, hour: Int, n: Int = 0) =
        db.confirm(CLOCK, caller(n), ConfirmRequest(f.branchId, f.typeId, f.at(TUESDAY, hour)))

    private fun outbox(id: BookingId, event: String) =
        db.count("SELECT count(*) FROM outbox WHERE booking_id = ? AND event = ?", id, event)

    private fun status(id: BookingId) = db.read { c ->
        c.query("SELECT status, advisor_id, version, lower(period) FROM booking WHERE id = ?", id) {
            listOf(
                it.getString(1), AdvisorId(it.getObject(2, UUID::class.java)), it.getInt(3),
                it.getTimestamp(4).toInstant(),
            )
        }.single()
    }

    private fun reassign(f: Fixture, advisor: AdvisorId) = db.inBranchTx(f.branchId, LockMode.EXCLUSIVE) {
        reconcile(advisor)
    }

    private fun leave(f: Fixture, advisor: AdvisorId, from: Int, to: Int) =
        db.inBranchTx(f.branchId, LockMode.EXCLUSIVE) {
            val span = Span(f.at(TUESDAY, from), f.at(TUESDAY, to))
            addShift(advisor, span, ShiftKind.LEAVE)
            reconcile(advisor)
        }

    fun `an advisor off sick hands the booking to a free colleague, once`() {
        val f = Fixture(db)
        val second = f.advisor()
        val view = book(f, 10)
        assertEquals(f.advisorId, view.advisorId)
        assertEquals(1, leave(f, f.advisorId, 9, 12))
        assertEquals(listOf("CONFIRMED", second, 2), status(view.id).take(3))
        assertEquals(1, outbox(view.id, "ADVISOR_CHANGED"))
        assertEquals(0, reassign(f, f.advisorId))
        assertEquals(1, outbox(view.id, "ADVISOR_CHANGED"))
        assertEquals(2, db.count("SELECT count(*) FROM audit WHERE booking_id = ?", view.id))
    }

    fun `a rerun after the job already ran writes no new rows`() {
        val f = Fixture(db)
        val second = f.advisor()
        val view = book(f, 10)
        db.exec(
            "INSERT INTO advisor_shift (advisor_id, period, kind) VALUES (?, tstzrange(?, ?, '[)'), 'LEAVE')",
            f.advisorId, f.at(TUESDAY, 9), f.at(TUESDAY, 12),
        )
        assertEquals(1, reassign(f, f.advisorId))
        assertEquals(0, reassign(f, f.advisorId))
        assertEquals(second, status(view.id)[1])
        assertEquals(2, db.count("SELECT count(*) FROM outbox WHERE booking_id = ?", view.id))
    }

    fun `with no one free the booking is cancelled and mailed`() {
        val f = Fixture(db)
        val view = book(f, 10)
        leave(f, f.advisorId, 9, 12)
        assertEquals("CANCELLED", status(view.id)[0])
        assertEquals(1, outbox(view.id, "CANCELLED"))
        val e = assertFailsWith<ModulithException> { db.cancel(f.staffHere(), view.id, view.version) }
        assertEquals("stale_version", e.errorCode)
    }

    fun `a taken colleague does not get a double booking`() {
        val f = Fixture(db)
        val second = f.advisor()
        val mine = book(f, 10, 0)
        val theirs = book(f, 10, 1)
        assertEquals(setOf(f.advisorId, second), setOf(mine.advisorId, theirs.advisorId))
        val victim = if (mine.advisorId == f.advisorId) mine else theirs
        val kept = if (victim === mine) theirs else mine
        leave(f, f.advisorId, 9, 12)
        assertEquals("CANCELLED", status(victim.id)[0])
        assertEquals(listOf("CONFIRMED", second), status(kept.id).take(2))
    }

    fun `a shorter opening span moves the booking to the nearest free time, or cancels it`() {
        val f = Fixture(db)
        val moved = book(f, 10)
        db.inBranchTx(f.branchId, LockMode.EXCLUSIVE) {
            val span = Span(f.at(TUESDAY, 9), f.at(TUESDAY, 17))
            val gap = listOf(Span(f.at(TUESDAY, 9), f.at(TUESDAY, 10)), Span(f.at(TUESDAY, 11), f.at(TUESDAY, 17)))
            putOpeningHours(gap)
            reconcile(within = span)
        }
        val now = status(moved.id)
        assertEquals("CONFIRMED", now[0])
        val start = now[3] as Instant
        assertTrue(start < f.at(TUESDAY, 10) || start >= f.at(TUESDAY, 11), "$start is inside the gap")
        assertEquals(1, outbox(moved.id, "RESCHEDULED"))

        val g = Fixture(db)
        val cancelled = book(g, 10)
        db.exec("DELETE FROM opening_hours WHERE branch_id = ?", g.branchId)
        db.inBranchTx(g.branchId, LockMode.EXCLUSIVE) {
            reconcile(within = Span(g.at(TUESDAY, 0), g.at(TUESDAY.plusDays(1), 0)))
        }
        assertEquals("CANCELLED", status(cancelled.id)[0])
        assertEquals(1, outbox(cancelled.id, "CANCELLED"))
    }

    fun `deactivating an advisor reassigns their future bookings`() {
        val f = Fixture(db)
        val second = f.advisor()
        val view = book(f, 10)
        db.inBranchTx(f.branchId, LockMode.EXCLUSIVE) {
            setActive(f.advisorId, false)
            reconcile(f.advisorId)
        }
        assertEquals(second, status(view.id)[1])
        val failure = assertFailsWith<ModulithException> { db.cancel(f.staffHere(), view.id, 1) }
        assertEquals(HttpStatusCode.Conflict, failure.statusCode)
    }
}

private class OutboxCases {
    private val db = TestDb.create()
    private val f = Fixture(db)
    private val fake = SendGridStub()
    private val mail = testRoot(db, sendgridUrl = fake.url).booking.mailDelivery
    private val bookingId = f.book(f.customer(), f.advisorId, f.at(TUESDAY, 10), f.at(TUESDAY, 10, 30))

    fun clean() {
        db.exec("DELETE FROM outbox")
        fake.reset()
    }

    private fun rows(count: Int, event: String = "CONFIRMED") = db.exec(
        "INSERT INTO outbox (booking_id, event, version, payload) " +
            "SELECT ?, ?, v, '{}'::jsonb FROM generate_series(1, ?) v",
        bookingId, event, count,
    )

    private fun unsent() = db.count("SELECT count(*) FROM outbox WHERE sent_at IS NULL")

    fun `a row is sent to SendGrid v3 with the key, then marked sent`() {
        rows(1, "ADVISOR_CHANGED")
        assertEquals(1, mail.runOnce())
        val (auth, body) = fake.requests.single()
        assertEquals("Bearer test-key", auth)
        assertTrue("c@example.com" in body && "bank@example.com" in body && "Your advisor changed" in body, body)
        assertTrue("Booking: ${bookingId.value}." in body, body)
        assertEquals(0, unsent())
        assertEquals(0, mail.runOnce())
        assertEquals(1, fake.requests.size)
    }

    fun `a 5xx leaves the row unsent, backs off, and a later success sends it`() {
        rows(1)
        fake.status = 500
        val worker = mail
        assertEquals(1, worker.runOnce())
        assertEquals(1, unsent())
        assertEquals(1, db.count("SELECT attempts FROM outbox"))
        assertEquals(1, db.count("SELECT count(*) FROM outbox WHERE next_attempt_at > now()"))
        assertEquals(0, worker.runOnce())
        assertEquals(1, fake.requests.size)
        db.exec("UPDATE outbox SET next_attempt_at = now()")
        fake.status = 202
        assertEquals(1, worker.runOnce())
        assertEquals(0, unsent())
    }

    fun `two workers never take the same row`() {
        rows(ROWS)
        fake.delayMillis = 2
        val pool = Executors.newFixedThreadPool(2)
        val done = (1..2).map {
            pool.submit {
                val worker = mail
                while (worker.runOnce() > 0) Unit
            }
        }
        done.forEach { it.get(60, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(ROWS, fake.requests.size)
        assertEquals(0, unsent())
    }

    fun `rows locked by a worker that has not finished are skipped, a`() {
        rows(1)
        val dead = db.ds.connection
        dead.autoCommit = false
        dead.query("SELECT id FROM outbox WHERE sent_at IS NULL FOR UPDATE") { it.getObject(1, UUID::class.java) }
        assertEquals(0, mail.runOnce())
        assertEquals(0, fake.requests.size)
        dead.rollback()
        dead.close()
        assertEquals(1, mail.runOnce())
        assertEquals(1, fake.requests.size)
    }

    fun `sent rows older than 30 days are pruned`() {
        rows(3)
        db.exec("UPDATE outbox SET sent_at = now() - interval '31 days' WHERE version = 1")
        db.exec("UPDATE outbox SET sent_at = now() - interval '1 day' WHERE version = 2")
        assertEquals(1, mail.prune())
        assertEquals(2, db.count("SELECT count(*) FROM outbox"))
        assertEquals(1, unsent())
    }
}

private class BranchLockCases {
    private val db = TestDb.create()
    private val f = Fixture(db)
    private val pool = Executors.newCachedThreadPool()
    private val span = Span(f.at(TUESDAY, 12), f.at(TUESDAY, 13))

    fun stop() {
        pool.shutdownNow()
    }

    /** Every schedule write path, with the rows it needs created first. */
    private fun writePaths(): Map<String, BranchTx.() -> Unit> {
        val shift = f.shift(f.advisorId, f.at(TUESDAY, 15), f.at(TUESDAY, 16), "LEAVE")
        return mapOf(
            "putOpeningHours" to fun BranchTx.() { putOpeningHours(listOf(Span(f.at(TUESDAY, 8), f.at(TUESDAY, 18)))) },
            "addShift" to fun BranchTx.() { addShift(f.advisorId, span, ShiftKind.LEAVE) },
            "removeShift" to fun BranchTx.() { removeShift(f.advisorId, shift) },
            "grantSkill" to fun BranchTx.() { grantSkill(f.advisorId, f.skillId) },
            "revokeSkill" to fun BranchTx.() { revokeSkill(f.advisorId, f.skillId) },
            "setActive" to fun BranchTx.() { setActive(f.advisorId, true) },
        )
    }

    /** Holds the branch lock until [release] is counted down. */
    private fun hold(mode: LockMode, release: CountDownLatch): Future<*> {
        val held = CountDownLatch(1)
        val job = pool.submit {
            db.inBranchTx(f.branchId, mode) {
                held.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        assertTrue(held.await(5, TimeUnit.SECONDS))
        return job
    }

    private fun someoneWaitsOnALock(): Boolean = db.count(
        "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND datname = current_database()",
    ) > 0

    private fun awaitBlocked(job: Future<*>) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!someoneWaitsOnALock() && System.nanoTime() < deadline) Thread.sleep(20)
        assertTrue(someoneWaitsOnALock(), "the write never reached the lock")
        assertFalse(job.isDone, "the write finished while the lock was held")
    }

    fun `every schedule write waits for a shared holder`() {
        for ((name, write) in writePaths()) {
            val release = CountDownLatch(1)
            val holder = hold(LockMode.SHARED, release)
            val job = pool.submit { db.inBranchTx(f.branchId, LockMode.EXCLUSIVE, write) }
            try {
                awaitBlocked(job)
            } finally {
                release.countDown()
            }
            holder.get(5, TimeUnit.SECONDS)
            job.get(5, TimeUnit.SECONDS)
            println("blocked then ran: $name")
        }
    }

    fun `a second exclusive waits and a confirm waits for an exclusive`() {
        for (second in listOf(LockMode.EXCLUSIVE, LockMode.SHARED)) {
            val release = CountDownLatch(1)
            val holder = hold(LockMode.EXCLUSIVE, release)
            val job = pool.submit { db.inBranchTx(f.branchId, second) { } }
            try {
                awaitBlocked(job)
            } finally {
                release.countDown()
            }
            holder.get(5, TimeUnit.SECONDS)
            job.get(5, TimeUnit.SECONDS)
        }
    }

    fun `shared holders do not block each other`() {
        val release = CountDownLatch(1)
        val holder = hold(LockMode.SHARED, release)
        try {
            pool.submit { db.inBranchTx(f.branchId, LockMode.SHARED) { } }.get(5, TimeUnit.SECONDS)
        } finally {
            release.countDown()
        }
        holder.get(5, TimeUnit.SECONDS)
    }

    fun `a write under a shared lock is refused`() {
        for ((_, write) in writePaths()) {
            assertFailsWith<IllegalStateException> { db.inBranchTx(f.branchId, LockMode.SHARED, write) }
        }
    }

    fun `an unknown branch is not found`() {
        assertFailsWith<ModulithException> { db.inBranchTx(BranchId(UUID.randomUUID()), LockMode.SHARED) { } }
    }
}

private class MigrationsCases {
    private val db = TestDb.create()
    private val f = Fixture(db)
    private val nine = f.at(TUESDAY, 9)
    private val ten = f.at(TUESDAY, 10)
    private val eleven = f.at(TUESDAY, 11)
    private val twelve = f.at(TUESDAY, 12)

    // One row per migration file shipped in src/main/resources/db/migration.
    private fun migrationFiles(): Int {
        val dir = checkNotNull(javaClass.classLoader.getResource("db/migration")) { "no db/migration on the classpath" }
        return File(dir.toURI()).list().orEmpty().count { it.endsWith(".sql") }
    }

    private fun sqlState(block: () -> Unit) = assertFailsWith<SQLException> { block() }.sqlState

    fun `seed and rerun are applied once`() {
        assertEquals(50, db.count("SELECT count(*) FROM branch WHERE name LIKE 'Branch %'"))
        db.migrate()
        assertEquals(migrationFiles(), db.count("SELECT count(*) FROM flyway_schema_history WHERE success"))
    }

    fun `uuidv7 makes a version 7 RFC variant id from the current time`() {
        val id = db.read { c -> c.query("SELECT uuidv7()") { it.getObject(1, UUID::class.java) }.single() }
        assertEquals(7, id.version())
        assertEquals(2, id.variant())
        assertTrue(abs((id.mostSignificantBits ushr 16) - System.currentTimeMillis()) < 60_000)
    }

    fun `overlapping bookings of one advisor are refused`() {
        val advisor = f.advisor()
        f.book(f.customer(), advisor, ten, eleven)
        assertEquals(EXCLUSION, sqlState { f.book(f.customer(), advisor, f.at(TUESDAY, 10, 30), twelve) })
    }

    fun `touching ranges and other advisors do not overlap`() {
        val advisor = f.advisor()
        f.book(f.customer(), advisor, ten, eleven)
        f.book(f.customer(), advisor, eleven, f.at(TUESDAY, 11, 30))
        f.book(f.customer(), advisor, nine, ten)
        f.book(f.customer(), f.advisor(), ten, eleven)
    }

    fun `a cancelled booking frees the time`() {
        val advisor = f.advisor()
        f.book(f.customer(), advisor, ten, eleven, status = "CANCELLED")
        f.book(f.customer(), advisor, ten, eleven)
        f.book(f.customer(), advisor, ten, eleven, status = "CANCELLED")
    }

    fun `completed and no-show bookings keep the time`() {
        for (status in listOf("COMPLETED", "NO_SHOW")) {
            val advisor = f.advisor()
            f.book(f.customer(), advisor, ten, eleven, status = status)
            assertEquals(EXCLUSION, sqlState { f.book(f.customer(), advisor, ten, eleven) }, status)
        }
    }

    fun `a customer has one live booking per day`() {
        val customer = f.customer()
        val first = f.book(customer, f.advisor(), ten, eleven)
        assertEquals(UNIQUE, sqlState { f.book(customer, f.advisor(), twelve, f.at(TUESDAY, 13)) })
        f.book(customer, f.advisor(), twelve, f.at(TUESDAY, 13), day = TUESDAY.plusDays(1))
        db.exec("UPDATE booking SET status = 'CANCELLED' WHERE id = ?", first)
        f.book(customer, f.advisor(), twelve, f.at(TUESDAY, 13))
    }

    fun `completed and no-show bookings still use the customer's day`() {
        for (status in listOf("COMPLETED", "NO_SHOW")) {
            val customer = f.customer()
            f.book(customer, f.advisor(), ten, eleven, status = status)
            assertEquals(UNIQUE, sqlState { f.book(customer, f.advisor(), twelve, f.at(TUESDAY, 13)) }, status)
        }
    }

    fun `outbox is unique per booking, event and version`() {
        val id = f.book(f.customer(), f.advisor(), ten, eleven)
        val sql = "INSERT INTO outbox (booking_id, event, version, payload) VALUES (?, ?, ?, '{}'::jsonb)"
        db.exec(sql, id, "CONFIRMED", 1)
        db.exec(sql, id, "CONFIRMED", 2)
        db.exec(sql, id, "CANCELLED", 1)
        assertEquals(UNIQUE, sqlState { db.exec(sql, id, "CONFIRMED", 1) })
    }

    fun `ranges must be bounded and not empty`() {
        val same: Instant = ten
        val sql = "INSERT INTO opening_hours (branch_id, period) VALUES (?, tstzrange(?, ?, '[)'))"
        assertEquals("23514", sqlState { db.exec(sql, f.branchId, same, same) })
    }

    fun `opening spans of one branch cannot overlap, adjacent ones can`() {
        val g = Fixture(db)
        val sql = "INSERT INTO opening_hours (branch_id, period) VALUES (?, tstzrange(?, ?, '[)'))"
        assertEquals(EXCLUSION, sqlState { db.exec(sql, g.branchId, g.at(TUESDAY, 12), g.at(TUESDAY, 18)) })
        g.openSpans(TUESDAY, g.at(TUESDAY, 9) to g.at(TUESDAY, 12))
        db.exec(sql, g.branchId, g.at(TUESDAY, 12), g.at(TUESDAY, 18))
        val other = Fixture(db)   // another branch has its own seeded spans, which must be cleared first
        other.openSpans(TUESDAY)
        db.exec(sql, other.branchId, g.at(TUESDAY, 12), g.at(TUESDAY, 18))
    }
}

private class AuthorizerCases {
    private val db = TestDb.create()

    fun `boot seeds the catalogue once and every declared operation has a row`() {
        testRoot(db).booking.authorizerBoot.boot()
        testRoot(db).booking.authorizerBoot.boot()
        assertEquals(Operations.all.size, db.count("SELECT count(*) FROM authz_operation"))
        assertEquals(1, db.count("SELECT count(*) FROM authz_seed_ledger"))
        assertEquals(2, db.count("SELECT count(*) FROM authz_permission_set_grant WHERE permission_set = 'staff'"))
        assertEquals(4, db.count("SELECT count(*) FROM authz_permission_set_grant WHERE permission_set = 'manager'"))
    }

    fun `a declared operation without a catalogue row refuses boot`() {
        testRoot(db).booking.authorizerBoot.boot()
        db.exec("DELETE FROM authz_operation WHERE id = ?", Operations.StaffCalendarRead.id)
        val failure = assertFailsWith<ModulithException> { testRoot(db).booking.authorizerBoot.boot() }
        assertEquals(HttpStatusCode.InternalServerError, failure.statusCode)
        assertTrue(Operations.StaffCalendarRead.id in failure.metadata.getValue("operations"))
    }

    fun `a block with the same id runs once`() {
        var runs = 0
        repeat(2) { db.inTx { applyOnce("test-block") { runs++ } } }
        assertEquals(1, runs)
    }
}

val BookingIntegrationTest by testSuite("booking integration", testConfig = TestConfig.testScope(isEnabled = false)) {
    testSuite("openapi") {
        test("every route is described under its own operationId") {
            stove {
                http {
                    getResponse<String>("/openapi.json") { res ->
                        assertEquals(HttpStatusCode.OK.value, res.status)
                        val paths = Json.parseToJsonElement(res.body()).jsonObject["paths"]!!.jsonObject
                        val ids = paths.values.flatMap { item ->
                            item.jsonObject.filterKeys { it in METHODS }.values.map { operationId(it.jsonObject) }
                        }
                        assertEquals(ids.toSet().size, ids.size, "operationIds must be unique: $ids")
                        assertEquals(DOCUMENTED_ROUTES, ids.size, "$ids")
                    }
                }
            }
        }
    }

    val routes = lazy { RoutesCases() }
    testSuite("routes", testConfig = suiteEnd()) {
        test("the picker lists free times and a confirm shows up in them") {
            routes.value.`the picker lists free times and a confirm shows up in them`()
        }
        test("a conflict answers 409 with nearby times as JSON") {
            routes.value.`a conflict answers 409 with nearby times as JSON`()
        }
        test("tokens decide who may call what") {
            routes.value.`tokens decide who may call what`()
        }
        test("branches are listed by skill, ten at a time") {
            routes.value.`branches are listed by skill, ten at a time`()
        }
        test("changing opening hours displaces a booking that falls outside them") {
            routes.value.`changing opening hours displaces a booking that falls outside them`()
        }
        test("a span PUT replaces only the spans inside its window") {
            routes.value.`a span PUT replaces only the spans inside its window`()
        }
        test("a body with overlapping or empty spans is 400 and changes nothing") {
            routes.value.`a body with overlapping or empty spans is 400 and changes nothing`()
        }
        test("a free-times window needs from before to and at most 31 days") {
            routes.value.`a free-times window needs from before to and at most 31 days`()
        }
        test("malformed JSON is 400 invalid_request") {
            routes.value.`malformed JSON is 400 invalid_request`()
        }
        test("an unknown skill id is 409, not a server error") {
            routes.value.`an unknown skill id is 409, not a server error`()
        }
        test("a manager reads opening hours, advisors and shifts, and a clerk gets 403") {
            routes.value.`a manager reads opening hours, advisors and shifts, and a clerk gets 403`()
        }
    }

    val auth = lazy { AuthCases() }
    testSuite("auth", testConfig = suiteEnd { if (auth.isInitialized()) auth.value.stop() }) {
        test("no token is 401, a token of the wrong kind is 403") {
            auth.value.`no token is 401, a token of the wrong kind is 403`()
        }
        test("a token for another audience is 401") {
            auth.value.`a token for another audience is 401`()
        }
        test("staff without an assignment, or with one for another branch, get 403") {
            auth.value.`staff without an assignment, or with one for another branch, get 403`()
        }
        test("an expired or not yet valid assignment is 403") {
            auth.value.`an expired or not yet valid assignment is 403`()
        }
        test("staff with no assignment get 409 booking_not_found on an unknown booking, before the branch check") {
            auth.value.`staff with no assignment get 409 booking_not_found on an unk`()
        }
        test("schedule reads need the manager permission set at the branch, the staff one is refused") {
            auth.value.`schedule reads need the manager permission set at the branch, the staff one is refused`()
        }
        test("a token without a staff permission set is 403 even with an assignment") {
            auth.value.`a token without a staff permission set is 403 even with an assignment`()
        }
        test("assigned staff reach the calendar and cancel, using the booking's own branch") {
            auth.value.`assigned staff reach the calendar and cancel, using the booking's own branch`()
        }
        test("only a manager changes the schedule") {
            auth.value.`only a manager changes the schedule`()
        }
        test("staff me lists today's assignments and needs a staff token") {
            auth.value.`staff me lists today's assignments and needs a staff token`()
        }
        test("a burst of staff calls never meets the customer key set, and customers still sign in") {
            auth.value.`a burst of staff calls never meets the customer key set, and customers still sign in`()
        }
    }

    val sse = lazy { SseCases() }
    testSuite("sse", testConfig = suiteEnd()) {
        test("an event arrives only after commit and none on rollback") {
            sse.value.`an event arrives only after commit and none on rollback`()
        }
        test("two Ktor instances both deliver a confirm") {
            sse.value.`two Ktor instances both deliver a confirm`()
        }
        test("a staff stream over HTTP receives the change") {
            sse.value.`a staff stream over HTTP receives the change`()
        }
    }

    val confirm = lazy { ConfirmCases() }
    testSuite("confirm", testConfig = suiteEnd { if (confirm.isInitialized()) confirm.value.stop() }) {
        test("confirm creates the booking with its outbox and audit rows") {
            confirm.value.`confirm creates the booking with its outbox and audit rows`()
        }
        test("rules are refused with 422 and a reason") {
            confirm.value.`rules are refused with 422 and a reason`()
        }
        test("a taken slot is 409 with nearby free times") {
            confirm.value.`a taken slot is 409 with nearby free times`()
        }
        test("an advisor on leave or without the skill gives 409") {
            confirm.value.`an advisor on leave or without the skill gives 409`()
        }
        test("a second slot the same day is refused and a replay returns the first booking") {
            confirm.value.`a second slot the same day is refused and a replay returns the first booking`()
        }
        test("a refused confirm leaves no rows and no notification") {
            confirm.value.`a refused confirm leaves no rows and no notification`()
        }
        test("a confirm waits for an opening-hours change and then sees it") {
            confirm.value.`a confirm waits for an opening-hours change and then sees it`()
        }
        test("free times on a London clock-change day come back as the right UTC instants") {
            confirm.value.`free times on a London clock-change day come back as the right UTC instants`()
        }
        test("one booking per branch day follows local midnight, not the UTC day") {
            confirm.value.`one booking per branch day follows local midnight, not the UTC day`()
        }
        test("many customers racing for one advisor and time give exactly one booking") {
            confirm.value.`many customers racing for one advisor and time give exactly one booking`()
        }
        test("the same confirm sent in parallel makes one booking and every answer matches") {
            confirm.value.`the same confirm sent in parallel makes one booking and every answer matches`()
        }
        test("a free advisor is used when the first one is taken") {
            confirm.value.`a free advisor is used when the first one is taken`()
        }
    }

    testSuite("change", testConfig = suiteEnd()) {
        test("cancel frees the time, bumps the version and writes mail and audit once") {
            ChangeCases().`cancel frees the time, bumps the version and writes mail and audit once`()
        }
        test("a stale version fails and changes nothing") {
            ChangeCases().`a stale version fails and changes nothing`()
        }
        test("a customer cannot touch another customer's booking, staff can") {
            ChangeCases().`a customer cannot touch another customer's booking, staff can`()
        }
        test("reschedule moves the booking and mails once") {
            ChangeCases().`reschedule moves the booking and mails once`()
        }
        test("reschedule to a taken time is 409 and to a time outside the hours is 409") {
            ChangeCases().`reschedule to a taken time is 409 and to a time outside the hours is 409`()
        }
        test("completed and no-show keep the time, need a past booking and send no mail") {
            ChangeCases().`completed and no-show keep the time, need a past booking and send no mail`()
        }
    }

    testSuite("reassign", testConfig = suiteEnd()) {
        test("an advisor off sick hands the booking to a free colleague, once") {
            ReassignCases().`an advisor off sick hands the booking to a free colleague, once`()
        }
        test("a rerun after the job already ran writes no new rows") {
            ReassignCases().`a rerun after the job already ran writes no new rows`()
        }
        test("with no one free the booking is cancelled and mailed") {
            ReassignCases().`with no one free the booking is cancelled and mailed`()
        }
        test("a taken colleague does not get a double booking") {
            ReassignCases().`a taken colleague does not get a double booking`()
        }
        test("a shorter opening span moves the booking to the nearest free time, or cancels it") {
            ReassignCases().`a shorter opening span moves the booking to the nearest free time, or cancels it`()
        }
        test("deactivating an advisor reassigns their future bookings") {
            ReassignCases().`deactivating an advisor reassigns their future bookings`()
        }
    }

    val outbox = lazy { OutboxCases() }
    testSuite(
        "outbox",
        testConfig = suiteEnd().aroundEachTest { elementAction ->
            outbox.value.clean()
            elementAction()
        },
    ) {
        test("a row is sent to SendGrid v3 with the key, then marked sent") {
            outbox.value.`a row is sent to SendGrid v3 with the key, then marked sent`()
        }
        test("a 5xx leaves the row unsent, backs off, and a later success sends it") {
            outbox.value.`a 5xx leaves the row unsent, backs off, and a later success sends it`()
        }
        test("two workers never take the same row") {
            outbox.value.`two workers never take the same row`()
        }
        test("rows locked by a worker that has not finished are skipped, and return when it dies") {
            outbox.value.`rows locked by a worker that has not finished are skipped, a`()
        }
        test("sent rows older than 30 days are pruned") {
            outbox.value.`sent rows older than 30 days are pruned`()
        }
    }

    val branchLock = lazy { BranchLockCases() }
    testSuite("branch lock", testConfig = suiteEnd { if (branchLock.isInitialized()) branchLock.value.stop() }) {
        test("every schedule write waits for a shared holder") {
            branchLock.value.`every schedule write waits for a shared holder`()
        }
        test("a second exclusive waits and a confirm waits for an exclusive") {
            branchLock.value.`a second exclusive waits and a confirm waits for an exclusive`()
        }
        test("shared holders do not block each other") {
            branchLock.value.`shared holders do not block each other`()
        }
        test("a write under a shared lock is refused") {
            branchLock.value.`a write under a shared lock is refused`()
        }
        test("an unknown branch is not found") {
            branchLock.value.`an unknown branch is not found`()
        }
    }

    val migrations = lazy { MigrationsCases() }
    testSuite("migrations", testConfig = suiteEnd()) {
        test("seed and rerun are applied once") {
            migrations.value.`seed and rerun are applied once`()
        }
        test("uuidv7 makes a version 7 RFC variant id from the current time") {
            migrations.value.`uuidv7 makes a version 7 RFC variant id from the current time`()
        }
        test("overlapping bookings of one advisor are refused") {
            migrations.value.`overlapping bookings of one advisor are refused`()
        }
        test("touching ranges and other advisors do not overlap") {
            migrations.value.`touching ranges and other advisors do not overlap`()
        }
        test("a cancelled booking frees the time") {
            migrations.value.`a cancelled booking frees the time`()
        }
        test("completed and no-show bookings keep the time") {
            migrations.value.`completed and no-show bookings keep the time`()
        }
        test("a customer has one live booking per day") {
            migrations.value.`a customer has one live booking per day`()
        }
        test("completed and no-show bookings still use the customer's day") {
            migrations.value.`completed and no-show bookings still use the customer's day`()
        }
        test("outbox is unique per booking, event and version") {
            migrations.value.`outbox is unique per booking, event and version`()
        }
        test("opening spans of one branch cannot overlap, adjacent ones can") {
            migrations.value.`opening spans of one branch cannot overlap, adjacent ones can`()
        }
        test("ranges must be bounded and not empty") {
            migrations.value.`ranges must be bounded and not empty`()
        }
    }

    testSuite("authorizer", testConfig = suiteEnd()) {
        test("boot seeds the catalogue once and every declared operation has a row") {
            AuthorizerCases().`boot seeds the catalogue once and every declared operation has a row`()
        }
        test("a declared operation without a catalogue row refuses boot") {
            AuthorizerCases().`a declared operation without a catalogue row refuses boot`()
        }
        test("a block with the same id runs once") {
            AuthorizerCases().`a block with the same id runs once`()
        }
    }
}
