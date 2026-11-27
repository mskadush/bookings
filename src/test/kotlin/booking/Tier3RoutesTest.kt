package booking

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.TestInstance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val KEY = Algorithm.HMAC256("tier3-secret")
private val HOMES = Directory(mapOf("bank-uk" to "uk", "bank-de" to "de"))

private fun customerToken(subject: String, tenant: String?): String =
    JWT.create().withIssuer("customer").withSubject(subject).withClaim("email", "$subject@example.com")
        .apply { if (tenant != null) withClaim(CUSTOMER_TENANT, tenant) }.sign(KEY)

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class Tier3RoutesTest {
    private val db = TestDb.create()
    private val store = MemoryRoomStore()
    private val room = WaitingRoom(store)
    private val runner = RoomRunner(db, store, EVE, RoomConfig(HOLD, Thresholds()))
    private val events = BranchEvents(db.cfg)
    private val tier3 = Tier3(events, CountingCache(FreeTimesCache.NONE, room), room, TenantGuard("uk", HOMES))

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application {
            module(
                db, EVE,
                { verifier(JWT.require(KEY).withIssuer("customer").build()) },
                { verifier(JWT.require(KEY).withIssuer("staff").build()) },
                tier3,
            )
        }
        block()
    }

    private suspend fun ApplicationTestBuilder.send(path: String, token: String, body: String? = null): HttpResponse =
        if (body == null) {
            client.get(path) { header(HttpHeaders.Authorization, "Bearer $token") }
        } else {
            client.post(path) {
                header(HttpHeaders.Authorization, "Bearer $token")
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }

    @Test
    fun `a token whose tenant is homed elsewhere, or names none, is 401 in this region`() = app {
        val f = scarce(db)
        val url = "/branches/${f.branchId}/free?type=${f.typeId}&day=$TUESDAY"
        assertEquals(HttpStatusCode.OK, send(url, customerToken("a", "bank-uk")).status)
        assertEquals(HttpStatusCode.Unauthorized, send(url, customerToken("a", "bank-de")).status)
        assertEquals(HttpStatusCode.Unauthorized, send(url, customerToken("a", null)).status)
    }

    @Test
    fun `picker views are counted for the waiting room`() = app {
        val f = scarce(db)
        val before = store.window(f.branchId).views
        send("/branches/${f.branchId}/free?type=${f.typeId}&day=$TUESDAY", customerToken("v", "bank-uk"))
        assertEquals(before + 1, store.window(f.branchId).views)
    }

    @Test
    fun `with the room on a direct confirm is 429, and the room's own path ends in a booking`() = app {
        val f = scarce(db)
        db.exec("UPDATE branch SET waiting_room_mode = 'ON' WHERE id = ?", f.branchId)
        runner.tick()
        val me = customerToken("sam", "bank-uk")
        val direct = send("/bookings", me, """{"branchId":${f.branchId},"typeId":${f.typeId},"start":"${f.at(TUESDAY, 9)}"}""")
        assertEquals(HttpStatusCode.TooManyRequests, direct.status)

        val joined = send("/branches/${f.branchId}/waiting-room", me, """{"typeId":${f.typeId},"day":"$TUESDAY"}""")
        assertEquals(HttpStatusCode.OK, joined.status)
        assertEquals("QUEUED", Json.parseToJsonElement(joined.bodyAsText()).jsonObject["state"]!!.jsonPrimitive.content)
        runner.tick()

        val mine = Json.parseToJsonElement(send("/branches/${f.branchId}/waiting-room", me).bodyAsText()).jsonObject
        assertEquals("ADMITTED", mine["state"]!!.jsonPrimitive.content)
        val hold = mine["hold"]!!.jsonObject
        val id = hold["bookingId"]!!.jsonPrimitive.content
        val version = hold["version"]!!.jsonPrimitive.content
        val confirmed = send("/holds/$id/confirm", me, """{"version":$version}""")
        assertEquals(HttpStatusCode.OK, confirmed.status)
        assertTrue("CONFIRMED" in confirmed.bodyAsText())
        val stranger = send("/holds/$id/confirm", customerToken("eve", "bank-uk"), """{"version":${version.toInt() + 1}}""")
        assertEquals(HttpStatusCode.NotFound, stranger.status)
    }
}
