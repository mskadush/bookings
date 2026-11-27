package booking.platform.infrastructure.persistence.columns

import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Table
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

// Replaced by org.jetbrains.exposed:exposed-java-time (timestampWithTimeZone, date, time).
// Delete this file when that module is added.

private fun instantFromDb(value: Any): Instant = when (value) {
    is Instant -> value
    is OffsetDateTime -> value.toInstant()
    is java.sql.Timestamp -> value.toInstant()
    else -> parseInstant(value.toString())
}

/** A `timestamptz` column read and written as an [Instant]. */
fun Table.timestamptz(name: String): Column<Instant> = registerColumn(
    name,
    PgType<Instant>("TIMESTAMPTZ", ::instantFromDb, { it.atOffset(ZoneOffset.UTC) }),
)

/** A `date` column as a [LocalDate]. */
fun Table.pgDate(name: String): Column<LocalDate> = registerColumn(
    name,
    PgType<LocalDate>("DATE", { (it as? java.sql.Date)?.toLocalDate() ?: LocalDate.parse(it.toString()) }),
)

/** A `time` column as a [LocalTime]. */
fun Table.pgTime(name: String): Column<LocalTime> = registerColumn(
    name,
    PgType<LocalTime>("TIME", { (it as? java.sql.Time)?.toLocalTime() ?: LocalTime.parse(it.toString()) }),
)
