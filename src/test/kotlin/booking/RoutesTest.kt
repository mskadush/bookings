package booking

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.TestInstance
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
        application { module(db, CLOCK, customerAuth, staffAuth) }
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
            setBody("""{"branchId":${f.branchId},"typeId":${f.typeId},"start":"${f.at(TUESDAY, 9)}"}""")
        }
        assertEquals(HttpStatusCode.Created, confirm.status)
        val again = client.post("/bookings") {
            header(HttpHeaders.Authorization, "Bearer $customer")
            contentType(ContentType.Application.Json)
            setBody("""{"branchId":${f.branchId},"typeId":${f.typeId},"start":"${f.at(TUESDAY, 9)}"}""")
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
            setBody("""{"branchId":${f.branchId},"typeId":${f.typeId},"start":"${f.at(TUESDAY, 15)}"}""")
        }
        assertEquals(HttpStatusCode.Created, post(token("customer", "first")).status)
        val second = post(other)
        assertEquals(HttpStatusCode.Conflict, second.status)
        val json = Json.parseToJsonElement(second.bodyAsText()).jsonObject
        assertEquals("slot_taken", json["error"]!!.jsonPrimitive.content)
        assertTrue((json["nearby"] as JsonArray).isNotEmpty())
    }

    @Test
    fun `tokens decide who may call what`() = app {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/types").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/types") { header(HttpHeaders.Authorization, "Bearer $staff") }.status)
        assertEquals(HttpStatusCode.OK, client.get("/types") { header(HttpHeaders.Authorization, "Bearer $customer") }.status)
        val hours = """{"open":"08:00","close":"18:00"}"""
        val asCustomer = client.put("/staff/branches/${f.branchId}/opening-hours/1") {
            header(HttpHeaders.Authorization, "Bearer $customer")
            contentType(ContentType.Application.Json)
            setBody(hours)
        }
        assertEquals(HttpStatusCode.Unauthorized, asCustomer.status)
        val asStaff = client.put("/staff/branches/${f.branchId}/opening-hours/1") {
            header(HttpHeaders.Authorization, "Bearer $staff")
            contentType(ContentType.Application.Json)
            setBody(hours)
        }
        assertEquals(HttpStatusCode.NoContent, asStaff.status)
        assertEquals(1, db.count("SELECT count(*) FROM opening_hours WHERE branch_id = ? AND open_time = '08:00'", f.branchId))
    }

    @Test
    fun `branches are listed by skill, ten at a time`() = app {
        val seeded = db.read { c -> c.query("SELECT id FROM skill WHERE name = 'Mortgage'") { it.getLong(1) }.single() }
        val page = client.get("/branches?skill=$seeded") { header(HttpHeaders.Authorization, "Bearer $customer") }
        assertEquals(10, Json.parseToJsonElement(page.bodyAsText()).jsonArray.size)
    }
}
