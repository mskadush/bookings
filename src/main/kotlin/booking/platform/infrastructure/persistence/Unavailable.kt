package booking.platform.infrastructure.persistence

import io.ktor.http.HttpStatusCode
import za.skadush.framework.models.ModulithException
import java.sql.SQLException
import java.sql.SQLTransientConnectionException

private const val CONNECTION_EXCEPTION_CLASS = "08"

/** 500 `database_unavailable` when [cause] means no connection to a primary could be had, else null. */
fun unavailable(cause: Throwable): ModulithException? {
    val generations = generateSequence(cause) { it.cause?.takeIf { next -> next !== it } }.take(MAX_CAUSES)
    return if (generations.any { it.isConnectionFailure() }) {
        ModulithException(
            statusCode = HttpStatusCode.InternalServerError,
            errorCode = "database_unavailable",
            displayMessage = "We couldn't save that just now. Please try again.",
            message = "No primary database reachable",
        )
    } else {
        null
    }
}

private const val MAX_CAUSES = 8

// A pool that timed out waiting for a connection, or a driver error in SQLState class 08 (connection exception).
private fun Throwable.isConnectionFailure(): Boolean =
    this is SQLTransientConnectionException ||
        (this is SQLException && sqlState?.startsWith(CONNECTION_EXCEPTION_CLASS) == true)
