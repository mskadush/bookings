package booking.modules.booking.domain

import booking.platform.infrastructure.ktor.jsonStrings
import za.skadush.framework.models.ModulithException
import java.time.Instant
import booking.platform.infrastructure.ktor.conflict as conflictError

/** A 409 [code], carrying the [times] still free as the public `nearby` list. */
internal fun conflict(code: String, times: List<Instant> = emptyList(), cause: Throwable? = null): ModulithException {
    val body = if (times.isEmpty()) emptyMap() else mapOf("nearby" to jsonStrings(times.map { "$it" }))
    return conflictError(code, body, cause)
}
