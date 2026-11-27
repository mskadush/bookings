package booking.modules.booking.domain

import booking.modules.booking.outbound.persistence.models.Bookings
import booking.modules.booking.outbound.persistence.models.Customers
import booking.modules.booking.outbound.persistence.models.Outbox
import booking.platform.infrastructure.persistence.Db
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.math.min

private const val BATCH = 50
private const val OK_FROM = 200
private const val OK_TO = 299
private const val REQUEST_SECONDS = 10L
private val LOG = System.getLogger("booking.outbox")

private const val MAX_BACKOFF_SECONDS = 600L
private const val PRUNE_DAYS = 30L

/** Where and as whom mail goes: the SendGrid base URL, API key and sender address. */
class MailConfig(val baseUrl: String, val apiKey: String, val from: String)

private class Pending(val id: UUID, val event: String, val start: Instant, val email: String, val attempts: Int)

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
    fun runOnce(): Int = db.tx {
        val rows = Outbox.join(Bookings, JoinType.INNER, Outbox.bookingId, Bookings.id)
            .join(Customers, JoinType.INNER, Bookings.customerId, Customers.id)
            .selectAll()
            .where { Outbox.sentAt.isNull() and (Outbox.nextAttemptAt lessEq Instant.now()) }
            .orderBy(Outbox.id)
            .limit(BATCH)
            .forUpdate(ForUpdateOption.PostgreSQL.ForUpdate(ForUpdateOption.PostgreSQL.MODE.SKIP_LOCKED, Outbox))
            .map {
                Pending(
                    it[Outbox.id], it[Outbox.event], it[Bookings.period].start, it[Customers.email],
                    it[Outbox.attempts],
                )
            }
        for (row in rows) {
            val sent = send(row)
            Outbox.update({ Outbox.id eq row.id }) {
                if (sent) {
                    it[sentAt] = Instant.now()
                } else {
                    it[attempts] = row.attempts + 1
                    it[nextAttemptAt] = Instant.now().plusSeconds(backoffSeconds(row.attempts))
                }
            }
        }
        rows.size
    }

    /** Deletes rows sent more than 30 days ago. */
    fun prune(): Int = db.tx { Outbox.deleteWhere { sentAt less Instant.now().minus(Duration.ofDays(PRUNE_DAYS)) } }

    // 1, 2, 4 ... seconds, capped.
    private fun backoffSeconds(attempts: Int) = min(1L shl min(attempts, Long.SIZE_BITS - 2), MAX_BACKOFF_SECONDS)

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
            put("value", "$subject. Appointment time: ${row.start}.")
        }
        return buildJsonObject {
            put("personalizations", JsonArray(listOf(buildJsonObject { put("to", JsonArray(listOf(to))) })))
            put("from", buildJsonObject { put("email", mail.from) })
            put("subject", subject)
            put("content", JsonArray(listOf(content)))
        }
    }
}
