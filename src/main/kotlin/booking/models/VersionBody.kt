package booking.models

import kotlinx.serialization.Serializable

/** The version the client read. */
@Serializable
class VersionBody(val version: Int)
