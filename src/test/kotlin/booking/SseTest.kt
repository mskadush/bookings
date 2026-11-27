package booking

import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.TestInstance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val WAIT = 5000L
private const val QUIET = 700L

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SseTest {
    private val db = TestDb.create()
    private val f = Fixture(db)

    private fun BranchEvents.ready(): BranchEvents {
        val deadline = System.currentTimeMillis() + 10_000
        while (!listening && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertTrue(listening, "LISTEN connection did not open")
        return this
    }

    private fun confirm(n: Int, hour: Int) =
        db.confirm(CLOCK, caller(n), ConfirmRequest(f.branchId, f.typeId, f.at(TUESDAY, hour).toString()))

    @Test
    fun `an event arrives only after commit and none on rollback`() = runBlocking<Unit> {
        BranchEvents(db.cfg).ready().use { events ->
            val flow = events.events(f.branchId)
            val rolledBack = async(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
                withTimeoutOrNull(QUIET) { flow.first { "-7" in it } }
            }
            val failure = runCatching {
                db.tx { c ->
                    c.query("SELECT pg_notify(?, ?)", "branch_${f.branchId}", """{"bookingId":-7}""") { it.getString(1) }
                    error("boom")
                }
            }
            assertTrue(failure.isFailure)
            assertNull(rolledBack.await())

            val open = db.ds.connection
            open.autoCommit = false
            val early = async(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { withTimeoutOrNull(QUIET) { flow.first { "-8" in it } } }
            val late = async(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { withTimeoutOrNull(WAIT) { flow.first { "-8" in it } } }
            open.query("SELECT pg_notify(?, ?)", "branch_${f.branchId}", """{"bookingId":-8}""") { it.getString(1) }
            assertNull(early.await(), "event delivered before commit")
            open.commit()
            open.close()
            assertNotNull(late.await())
        }
    }

    @Test
    fun `two Ktor instances both deliver a confirm`() = runBlocking<Unit> {
        BranchEvents(db.cfg).ready().use { one ->
            BranchEvents(db.cfg).ready().use { two ->
                val a = async(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { withTimeout(WAIT) { one.events(f.branchId).first { "CONFIRMED" in it } } }
                val b = async(Dispatchers.Default, CoroutineStart.UNDISPATCHED) { withTimeout(WAIT) { two.events(f.branchId).first { "CONFIRMED" in it } } }
                val view = confirm(1, 10)
                assertTrue("\"bookingId\":${view.id}" in a.await())
                assertEquals(a.await(), b.await())
            }
        }
    }

    @Test
    @Timeout(40)
    fun `a staff stream over HTTP receives the change`() {
        val view = Fixture(db)
        db.exec(
            "INSERT INTO staff_assignment (staff_subject, branch_id, valid_from, valid_to, role) " +
                "VALUES ('sse-staff', ?, '2029-01-01', '2031-01-01', 'staff')",
            view.branchId,
        )
        sseOverHttp(view)
    }

    private fun sseOverHttp(g: Fixture) = testApplication {
        application { module(db, CLOCK, { verifier(com.auth0.jwt.JWT.require(SSE_ALG).withIssuer("customer").build()) }, { verifier(com.auth0.jwt.JWT.require(SSE_ALG).withIssuer("staff").build()) }) }
        val token = com.auth0.jwt.JWT.create().withIssuer("staff").withSubject("sse-staff")
            .withArrayClaim("roles", arrayOf("staff")).sign(SSE_ALG)
        client.prepareGet("/staff/branches/${g.branchId}/events") { header(HttpHeaders.Authorization, "Bearer $token") }.execute { resp ->
            val lines = resp.bodyAsChannel()
            withTimeout(WAIT) { assertEquals(": open", lines.readUTF8Line()) }
            delay(2000) // the process listener opens its LISTEN connection at start
            val who = caller(5)
            db.confirm(CLOCK, who, ConfirmRequest(g.branchId, g.typeId, g.at(TUESDAY, 10).toString()))
            val data = withTimeout(10_000) {
                var line = lines.readUTF8Line()
                while (line != null && "CONFIRMED" !in line) line = lines.readUTF8Line()
                line
            }
            assertNotNull(data)
            assertTrue(data.startsWith("data: "), data)
        }
    }
}

private val SSE_ALG = com.auth0.jwt.algorithms.Algorithm.HMAC256("sse-secret")
