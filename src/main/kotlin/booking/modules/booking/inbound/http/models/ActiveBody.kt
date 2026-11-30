package booking.modules.booking.inbound.http.models

import kotlinx.serialization.Serializable

/** The advisor's on/off switch. */
@Serializable
class ActiveBody(val active: Boolean)
