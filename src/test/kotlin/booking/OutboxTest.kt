package booking

import booking.modules.booking.domain.MailDeliveryService
import booking.modules.booking.outbound.mail.SendGridClient
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInstance
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val ROWS = 120

/** The JDK's HTTP server standing in for SendGrid: records requests, answers with [status]. */
private class FakeSendGrid {
    val requests = CopyOnWriteArrayList<Pair<String?, String>>()

    @Volatile var status = 202

    @Volatile var delayMillis = 0L
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newFixedThreadPool(4)
        createContext("/v3/mail/send") { ex ->
            val body = ex.requestBody.readBytes().decodeToString()
            requests.add(ex.requestHeaders.getFirst("Authorization") to body)
            if (delayMillis > 0) Thread.sleep(delayMillis)
            ex.sendResponseHeaders(status, -1)
            ex.close()
        }
        start()
    }
    val url = "http://127.0.0.1:${server.address.port}"

    fun stop() = server.stop(0)
}

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OutboxTest {
    private val db = TestDb.create()
    private val f = Fixture(db)
    private val fake = FakeSendGrid()
    private val mail = SendGridClient(fake.url, "test-key", "bank@example.com")
    private val bookingId = f.book(f.customer(), f.advisorId, f.at(TUESDAY, 10), f.at(TUESDAY, 10, 30))

    @AfterAll
    fun stop() = fake.stop()

    @BeforeEach
    fun clean() {
        db.exec("DELETE FROM outbox")
        fake.requests.clear()
        fake.status = 202
        fake.delayMillis = 0
    }

    private fun rows(count: Int, event: String = "CONFIRMED") = db.exec(
        "INSERT INTO outbox (booking_id, event, version, payload) " +
            "SELECT ?, ?, v, '{}'::jsonb FROM generate_series(1, ?) v",
        bookingId, event, count,
    )

    private fun unsent() = db.count("SELECT count(*) FROM outbox WHERE sent_at IS NULL")

    @Test
    fun `a row is sent to SendGrid v3 with the key, then marked sent`() {
        rows(1, "ADVISOR_CHANGED")
        assertEquals(1, MailDeliveryService(db, mail).runOnce())
        val (auth, body) = fake.requests.single()
        assertEquals("Bearer test-key", auth)
        assertTrue("c@example.com" in body && "bank@example.com" in body && "Your advisor changed" in body, body)
        assertEquals(0, unsent())
        assertEquals(0, MailDeliveryService(db, mail).runOnce())
        assertEquals(1, fake.requests.size)
    }

    @Test
    fun `a 5xx leaves the row unsent, backs off, and a later success sends it`() {
        rows(1)
        fake.status = 500
        val worker = MailDeliveryService(db, mail)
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

    @Test
    fun `two workers never take the same row`() {
        rows(ROWS)
        fake.delayMillis = 2
        val pool = Executors.newFixedThreadPool(2)
        val done = (1..2).map {
            pool.submit {
                val worker = MailDeliveryService(db, mail)
                while (worker.runOnce() > 0) Unit
            }
        }
        done.forEach { it.get(60, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(ROWS, fake.requests.size)
        assertEquals(0, unsent())
    }

    @Test
    fun `rows locked by a worker that has not finished are skipped, and return when it dies`() {
        rows(1)
        val dead = db.ds.connection
        dead.autoCommit = false
        dead.query("SELECT id FROM outbox WHERE sent_at IS NULL FOR UPDATE") { it.getObject(1, UUID::class.java) }
        assertEquals(0, MailDeliveryService(db, mail).runOnce())
        assertEquals(0, fake.requests.size)
        dead.rollback()
        dead.close()
        assertEquals(1, MailDeliveryService(db, mail).runOnce())
        assertEquals(1, fake.requests.size)
    }

    @Test
    fun `sent rows older than 30 days are pruned`() {
        rows(3)
        db.exec("UPDATE outbox SET sent_at = now() - interval '31 days' WHERE version = 1")
        db.exec("UPDATE outbox SET sent_at = now() - interval '1 day' WHERE version = 2")
        assertEquals(1, MailDeliveryService(db, mail).prune())
        assertEquals(2, db.count("SELECT count(*) FROM outbox"))
        assertEquals(1, unsent())
    }
}
