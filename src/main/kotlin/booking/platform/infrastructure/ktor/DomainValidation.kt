package booking.platform.infrastructure.ktor

import io.ktor.http.HttpStatusCode
import kotlinx.serialization.SerializationStrategy
import za.skadush.framework.models.ModulithException
import za.skadush.framework.validation.violationsOf

/**
 * Checks the single-field constraint annotations of a domain model the moment it is built.
 *
 * A domain model that breaks its own constraints is a bug in the code that built it, never a bad request, so the
 * answer is a 500 with the type and the broken fields in the metadata.
 */
fun <T> requireValidDomain(serializer: SerializationStrategy<T>, value: T) {
    val violations = violationsOf(serializer, value)
    if (violations.isEmpty()) return
    throw ModulithException(
        statusCode = HttpStatusCode.InternalServerError,
        errorCode = "domain_invariant_broken",
        displayMessage = "Something went wrong.",
        message = "Domain model failed its field constraints",
        metadata = mapOf(
            "type" to serializer.descriptor.serialName,
            "violations" to violations.joinToString("; ") { "${it.field}: ${it.message}" },
        ),
    )
}
