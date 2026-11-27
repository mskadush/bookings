package booking.platform.infrastructure.persistence

import org.jetbrains.exposed.v1.exceptions.ExposedSQLException

private const val EXCLUSION_VIOLATION = "23P01"
private const val UNIQUE_VIOLATION = "23505"
private const val FOREIGN_KEY_VIOLATION = "23503"

/** The constraint a failed statement broke, from its SQLState. */
enum class Violation(val sqlState: String) {
    /** The `booking_no_overlap` exclusion constraint: the advisor is busy then. */
    OVERLAP(EXCLUSION_VIOLATION),

    /** A unique index, such as `booking_one_per_day`. */
    UNIQUE(UNIQUE_VIOLATION),

    /** A foreign key that points at nothing. */
    MISSING_REFERENCE(FOREIGN_KEY_VIOLATION),
}

/** The [Violation] behind this failure, or null for any other SQL error. */
val ExposedSQLException.violation: Violation? get() = Violation.entries.firstOrNull { it.sqlState == sqlState }
