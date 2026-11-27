package booking

import booking.modules.booking.inbound.http.models.ConfirmRequest
import booking.modules.booking.outbound.events.BranchNotificationSource
import booking.platform.infrastructure.ktor.module
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val WAIT = 5000L
private const val QUIET = 700L
private const val POLL = 100L

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SseTest {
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

    @Test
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

    @Test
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
    @Test
    @Timeout(40)
    fun `a staff stream over HTTP receives the change`() {
        val g = Fixture(db)
        db.exec(
            "INSERT INTO staff_assignment (staff_subject, branch_id, valid_from, valid_to, role) " +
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
