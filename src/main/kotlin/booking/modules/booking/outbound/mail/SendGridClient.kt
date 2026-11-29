package booking.modules.booking.outbound.mail

import booking.modules.booking.domain.models.PendingMail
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

private const val OK_FROM = 200
private const val OK_TO = 299
private const val REQUEST_SECONDS = 10L
private val LOG = System.getLogger("booking.outbox")

private val SUBJECTS = mapOf(
    "CONFIRMED" to "Your booking is confirmed",
    "RESCHEDULED" to "Your booking time changed",
    "ADVISOR_CHANGED" to "Your advisor changed",
    "CANCELLED" to "Your booking was cancelled",
)

/** The SendGrid v3 mail API: base URL, API key and sender address. */
class SendGridClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val from: String,
    private val http: HttpClient = HttpClient.newHttpClient(),
) {
    /** Posts one mail. True only after a 2xx answer. */
    fun send(mail: PendingMail): Boolean {
        val request = HttpRequest.newBuilder(URI("${baseUrl.trimEnd('/')}/v3/mail/send"))
            .timeout(Duration.ofSeconds(REQUEST_SECONDS))
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body(mail).toString()))
            .build()
        return try {
            http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() in OK_FROM..OK_TO
        } catch (e: IOException) {
            LOG.log(System.Logger.Level.WARNING, "send failed for outbox row ${mail.id}", e)
            false
        }
    }

    private fun body(mail: PendingMail): JsonObject {
        val subject = SUBJECTS.getValue(mail.event)
        val to = buildJsonObject { put("email", mail.email) }
        val content = buildJsonObject {
            put("type", "text/plain")
            put("value", "$subject. Booking: ${mail.bookingId}. Appointment time: ${mail.start}.")
        }
        return buildJsonObject {
            put("personalizations", JsonArray(listOf(buildJsonObject { put("to", JsonArray(listOf(to))) })))
            put("from", buildJsonObject { put("email", from) })
            put("subject", subject)
            put("content", JsonArray(listOf(content)))
        }
    }
}
