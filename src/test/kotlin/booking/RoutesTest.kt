package booking

import booking.modules.booking.inbound.http.models.ConfirmRequest
import booking.platform.infrastructure.auth.AuthSetup
import booking.platform.infrastructure.ktor.module
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.TestInstance
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val ALGORITHM = Algorithm.HMAC256("test-secret")

private fun token(issuer: String, subject: String): String =
    JWT.create().withIssuer(issuer).withSubject(subject).withClaim("email", "$subject@example.com")
        .withArrayClaim("roles", arrayOf("staff", "manager")).sign(ALGORITHM)

private val customerAuth: AuthSetup = { verifier(JWT.require(ALGORITHM).withIssuer("customer").build()) }
private val staffAuth: AuthSetup = { verifier(JWT.require(ALGORITHM).withIssuer("staff").build()) }

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RoutesTest {
    private val db = TestDb.create()
    private val f = Fixture(db)
    private val customer = token("customer", "route-customer")
    private val staff = token("staff", "route-staff")

    init {
        db.exec(
            "INSERT INTO staff_assignment (staff_subject, branch_id, valid_from, valid_to, role) " +
                "VALUES ('route-staff', ?, '2029-01-01', '2031-01-01', 'manager')",
            f.branchId,
        )
    }

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { module(testRoot(db, customerAuth = customerAuth, staffAuth = staffAuth)) }
        block()
    }

    @Test
    fun `the picker lists free times and a confirm shows up in them`() = app {
        val f = Fixture(db) // own fixture: other tests book on the shared one
        val url = "/branches/${f.branchId}/free?type=${f.typeId}&day=$TUESDAY"
        val before = client.get(url) { header(HttpHeaders.Authorization, "Bearer $customer") }
        assertEquals(HttpStatusCode.OK, before.status)
        val body = Json.parseToJsonElement(before.bodyAsText()).jsonObject
        assertEquals("Europe/London", body["timeZone"]!!.jsonPrimitive.content)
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

    @Test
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

    @Test
    fun `tokens decide who may call what`() = app {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/types").status)
        val typesAsStaff = client.get("/types") { header(HttpHeaders.Authorization, "Bearer $staff") }
        assertEquals(HttpStatusCode.Forbidden, typesAsStaff.status)
        val typesAsCustomer = client.get("/types") { header(HttpHeaders.Authorization, "Bearer $customer") }
        assertEquals(HttpStatusCode.OK, typesAsCustomer.status)
        val hours = """{"open":"08:00","close":"18:00"}"""
        val asCustomer = client.put("/staff/branches/${f.branchId}/opening-hours/1") {
            header(HttpHeaders.Authorization, "Bearer $customer")
            contentType(ContentType.Application.Json)
            setBody(hours)
        }
        assertEquals(HttpStatusCode.Forbidden, asCustomer.status)
        val asStaff = client.put("/staff/branches/${f.branchId}/opening-hours/1") {
            header(HttpHeaders.Authorization, "Bearer $staff")
            contentType(ContentType.Application.Json)
            setBody(hours)
        }
        assertEquals(HttpStatusCode.NoContent, asStaff.status)
        val sql = "SELECT count(*) FROM opening_hours WHERE branch_id = ? AND open_time = '08:00'"
        assertEquals(1, db.count(sql, f.branchId))
    }

    @Test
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

    @Test
    fun `changing opening hours displaces a booking that falls outside them`() = app {
        val g = Fixture(db)
        db.exec(
            "INSERT INTO staff_assignment (staff_subject, branch_id, valid_from, valid_to, role) " +
                "VALUES ('route-staff', ?, '2029-01-01', '2031-01-01', 'manager')",
            g.branchId,
        )
        val view = db.confirm(CLOCK, caller(), ConfirmRequest(g.branchId, g.typeId, g.at(TUESDAY, 10)))
        val res = putJson(
            "/staff/branches/${g.branchId}/opening-hours/${TUESDAY.dayOfWeek.value}",
            """{"open":"13:00","close":"17:00"}""",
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

    @Test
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

    @Test
    fun `an unknown skill id is 409, not a server error`() = app {
        val res = putJson("/staff/branches/${f.branchId}/advisors/${f.advisorId}/skills/${UUID.randomUUID()}", "{}")
        assertEquals(HttpStatusCode.Conflict, res.status)
        val code = Json.parseToJsonElement(res.bodyAsText()).jsonObject["code"]!!.jsonPrimitive.content
        assertEquals("unknown_reference", code)
    }

    @Test
    fun `a manager reads closures, advisors and shifts, and a clerk gets 403`() = app {
        val g = Fixture(db)
        db.exec(
            "INSERT INTO staff_assignment (staff_subject, branch_id, valid_from, valid_to, role) " +
                "VALUES ('read-boss', ?, '2029-01-01', '2031-01-01', 'manager'), " +
                "('read-clerk', ?, '2029-01-01', '2031-01-01', 'staff')",
            g.branchId, g.branchId,
        )
        val closure = g.closure(g.at(TUESDAY, 12), g.at(TUESDAY, 13))
        val window = "from=${g.at(TUESDAY, 0)}&to=${g.at(TUESDAY, 23)}"
        val base = "/staff/branches/${g.branchId}"
        suspend fun get(path: String, who: String) =
            client.get(path) { header(HttpHeaders.Authorization, "Bearer ${bearer(who)}") }

        val closures = get("$base/closures?$window", "read-boss")
        assertEquals(HttpStatusCode.OK, closures.status)
        val first = items(closures.bodyAsText()).single().jsonObject
        assertEquals(closure.value, first["id"]!!.jsonPrimitive.content.let(UUID::fromString))
        assertEquals(g.at(TUESDAY, 12).toString(), first["from"]!!.jsonPrimitive.content)

        val advisors = items(get("$base/advisors", "read-boss").bodyAsText()).single().jsonObject
        assertEquals(g.advisorId.value, advisors["id"]!!.jsonPrimitive.content.let(UUID::fromString))
        val skills = advisors["skills"]!!.jsonArray.map { it.jsonPrimitive.content.let(UUID::fromString) }
        assertEquals(listOf(g.skillId.value), skills)

        val shifts = get("$base/advisors/${g.advisorId}/shifts?$window", "read-boss")
        assertEquals(HttpStatusCode.OK, shifts.status)
        val kind = items(shifts.bodyAsText()).single().jsonObject["kind"]!!
        assertEquals("SHIFT", kind.jsonPrimitive.content)

        val paths = listOf("$base/closures?$window", "$base/advisors", "$base/advisors/${g.advisorId}/shifts?$window")
        for (path in paths) {
            assertEquals(HttpStatusCode.Forbidden, get(path, "read-clerk").status, path)
        }
    }
}
