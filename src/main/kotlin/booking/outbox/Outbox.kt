package booking.outbox

import booking.Db
import booking.query
import booking.update
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.OffsetDateTime

private const val BATCH = 50
private const val OK_FROM = 200
private const val OK_TO = 299
private const val REQUEST_SECONDS = 10L
private val LOG = System.getLogger("booking.outbox")

private const val CLAIM_SQL = """
    SELECT o.id, o.event, lower(b.period) AS start, c.email
    FROM outbox o JOIN booking b ON b.id = o.booking_id JOIN customer c ON c.id = b.customer_id
    WHERE o.sent_at IS NULL AND o.next_attempt_at <= now()
    ORDER BY o.id LIMIT $BATCH FOR UPDATE OF o SKIP LOCKED"""
private const val BACKOFF_SQL = """
    UPDATE outbox SET attempts = attempts + 1,
        next_attempt_at = now() + interval '1 second' * least(power(2, attempts), 600) WHERE id = ?"""

/** Where and as whom mail goes: the SendGrid base URL, API key and sender address. */
class MailConfig(val baseUrl: String, val apiKey: String, val from: String)

private class Pending(val id: Long, val event: String, val start: OffsetDateTime, val email: String)

private val SUBJECTS = mapOf(
    "CONFIRMED" to "Your booking is confirmed",
    "RESCHEDULED" to "Your booking time changed",
    "ADVISOR_CHANGED" to "Your advisor changed",
    "CANCELLED" to "Your booking was cancelled",
)

/**
 * Sends outbox rows through the SendGrid v3 API, at least once.
 *
 * A batch is claimed with FOR UPDATE SKIP LOCKED and held until every send has been tried, so two workers never take
 * the same row and a crashed worker's rows return to the pool. A row is marked sent only after a 2xx answer.
 * SendGrid has no idempotency key, so a crash between send and commit can send a row twice.
 */
class OutboxWorker(
    private val db: Db,
    private val mail: MailConfig,
    private val http: HttpClient = HttpClient.newHttpClient(),
) {
    /** Claims one batch and tries each row. Returns how many rows it claimed. */
    fun runOnce(): Int = db.tx { c ->
        val rows = c.query(CLAIM_SQL) {
            val start = it.getObject("start", OffsetDateTime::class.java)
            Pending(it.getLong("id"), it.getString("event"), start, it.getString("email"))
        }
        for (row in rows) {
            val sql = if (send(row)) "UPDATE outbox SET sent_at = now() WHERE id = ?" else BACKOFF_SQL
            c.update(sql, row.id)
        }
        rows.size
    }

    /** Deletes rows sent more than 30 days ago. */
    fun prune(): Int = db.read { it.update("DELETE FROM outbox WHERE sent_at < now() - interval '30 days'") }

    private fun send(row: Pending): Boolean {
        val request = HttpRequest.newBuilder(URI("${mail.baseUrl.trimEnd('/')}/v3/mail/send"))
            .timeout(Duration.ofSeconds(REQUEST_SECONDS))
            .header("Authorization", "Bearer ${mail.apiKey}")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body(row).toString()))
            .build()
        return try {
            http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() in OK_FROM..OK_TO
        } catch (e: IOException) {
            LOG.log(System.Logger.Level.WARNING, "send failed for outbox row ${row.id}", e)
            false
        }
    }

    private fun body(row: Pending): JsonObject {
        val subject = SUBJECTS.getValue(row.event)
        val to = buildJsonObject { put("email", row.email) }
        val content = buildJsonObject {
            put("type", "text/plain")
            put("value", "$subject. Appointment time: ${row.start.toInstant()}.")
        }
        return buildJsonObject {
            put("personalizations", JsonArray(listOf(buildJsonObject { put("to", JsonArray(listOf(to))) })))
            put("from", buildJsonObject { put("email", mail.from) })
            put("subject", subject)
            put("content", JsonArray(listOf(content)))
        }
    }
}
