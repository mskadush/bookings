package booking.modules.booking.inbound.http.models

import kotlinx.serialization.Serializable

/** The version the client read. */
@Serializable
class VersionBody(val version: Int) {
    init {
        require(version >= 0) { "version must not be negative" }
    }
}
