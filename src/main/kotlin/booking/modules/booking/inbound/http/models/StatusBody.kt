package booking.modules.booking.inbound.http.models

import kotlinx.serialization.Serializable

private val FINAL_STATUSES = setOf("COMPLETED", "NO_SHOW")

/** COMPLETED or NO_SHOW. */
@Serializable
class StatusBody(val version: Int, val status: String) {
    init {
        require(version >= 0) { "version must not be negative" }
        require(status in FINAL_STATUSES) { "status must be one of $FINAL_STATUSES" }
    }
}
