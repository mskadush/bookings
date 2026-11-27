package booking

import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ColumnType
import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.QueryBuilder
import org.jetbrains.exposed.v1.core.QueryParameter
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.append
import org.postgresql.util.PGobject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

// Column types the stock Exposed set lacks: timestamptz as Instant, tstzrange as Span, date and time as java.time.
// The migrations own the schema; these objects only describe it.

private class PgType<T : Any>(
    private val sql: String,
    private val read: (Any) -> T,
    private val write: (T) -> Any = { it },
    private val literal: (T) -> String = { "'$it'" },
) : ColumnType<T>() {
    override fun sqlType() = sql

    override fun valueFromDB(value: Any): T = read(value)

    override fun notNullValueToDB(value: T): Any = write(value)

    override fun nonNullValueToString(value: T) = literal(value)
}

private val OFFSET_HOURS_ONLY = Regex("[+-]\\d{2}$")

private fun parseInstant(text: String): Instant {
    val iso = text.trim('"').replace(' ', 'T').let { if (OFFSET_HOURS_ONLY.containsMatchIn(it)) "$it:00" else it }
    return OffsetDateTime.parse(iso).toInstant()
}

private fun instantFromDb(value: Any): Instant = when (value) {
    is Instant -> value
    is OffsetDateTime -> value.toInstant()
    is java.sql.Timestamp -> value.toInstant()
    else -> parseInstant(value.toString())
}

private fun rangeText(span: Span) = "[${span.start},${span.end})"

// Postgres prints a range as ["2030-01-08 09:00:00+00","2030-01-08 17:00:00+00").
private fun rangeFromDb(value: Any): Span {
    val text = (value as? PGobject)?.value ?: value.toString()
    val (lo, hi) = text.substring(1, text.length - 1).split(',')
    return Span(parseInstant(lo), parseInstant(hi))
}

private fun rangeObject(span: Span) = PGobject().apply {
    type = "tstzrange"
    value = rangeText(span)
}

/** A `timestamptz` column read and written as an [Instant]. */
fun Table.timestamptz(name: String): Column<Instant> = registerColumn(
    name,
    PgType<Instant>("TIMESTAMPTZ", ::instantFromDb, { it.atOffset(ZoneOffset.UTC) }),
)

/** A `tstzrange` column read and written as a half-open [Span]. */
fun Table.tstzrange(name: String): Column<Span> = registerColumn(
    name,
    PgType<Span>("TSTZRANGE", ::rangeFromDb, ::rangeObject, { "'${rangeText(it)}'::tstzrange" }),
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

/** A `jsonb` column as its JSON text. */
fun Table.jsonb(name: String): Column<String> = registerColumn(
    name,
    PgType<String>("JSONB", { (it as? PGobject)?.value ?: it.toString() }, { json ->
        PGobject().apply {
            type = "jsonb"
            value = json
        }
    }),
)

/** `a && b` on two range expressions. */
private class Overlaps(private val left: Expression<*>, private val right: Expression<*>) : Op<Boolean>() {
    override fun toQueryBuilder(queryBuilder: QueryBuilder) {
        queryBuilder { append(left, " && ", right) }
    }
}

/** True when this range column overlaps [span]. */
infix fun Column<Span>.overlaps(span: Span): Op<Boolean> =
    Overlaps(this, QueryParameter(span, columnType))

object Banks : Table("bank") {
    val id = long("id").autoIncrement()
    val name = text("name")
    val bookingWindowDays = integer("booking_window_days").databaseGenerated()
    val minLeadMinutes = integer("min_lead_minutes").databaseGenerated()
    override val primaryKey = PrimaryKey(id)
}

object Branches : Table("branch") {
    val id = long("id").autoIncrement()
    val bankId = long("bank_id")
    val name = text("name")
    val timeZone = text("time_zone")
    val waitingRoomMode = text("waiting_room_mode").databaseGenerated()
    override val primaryKey = PrimaryKey(id)
}

/** A scheduled window in which a branch's waiting room is on. */
object WaitingRoomWindows : Table("waiting_room_window") {
    val id = long("id").autoIncrement()
    val branchId = long("branch_id")
    val period = tstzrange("period")
    override val primaryKey = PrimaryKey(id)
}

object OpeningHours : Table("opening_hours") {
    val branchId = long("branch_id")
    val dayOfWeek = integer("day_of_week")
    val openTime = pgTime("open_time")
    val closeTime = pgTime("close_time")
    override val primaryKey = PrimaryKey(branchId, dayOfWeek)
}

object Closures : Table("closure") {
    val id = long("id").autoIncrement()
    val branchId = long("branch_id")
    val period = tstzrange("period")
    val reason = text("reason").databaseGenerated()
    override val primaryKey = PrimaryKey(id)
}

object Advisors : Table("advisor") {
    val id = long("id").autoIncrement()
    val branchId = long("branch_id")
    val staffSubject = text("staff_subject")
    val active = bool("active").databaseGenerated()
    override val primaryKey = PrimaryKey(id)
}

object AdvisorSkills : Table("advisor_skill") {
    val advisorId = long("advisor_id")
    val skillId = long("skill_id")
    override val primaryKey = PrimaryKey(advisorId, skillId)
}

object AdvisorShifts : Table("advisor_shift") {
    val id = long("id").autoIncrement()
    val advisorId = long("advisor_id")
    val period = tstzrange("period")
    val kind = text("kind")
    override val primaryKey = PrimaryKey(id)
}

object AppointmentTypes : Table("appointment_type") {
    val id = long("id").autoIncrement()
    val name = text("name")
    val durationMinutes = integer("duration_minutes")
    val skillId = long("skill_id")
    override val primaryKey = PrimaryKey(id)
}

object Customers : Table("customer") {
    val id = long("id").autoIncrement()
    val externalSubject = text("external_subject")
    val email = text("email")
    override val primaryKey = PrimaryKey(id)
}

object StaffAssignments : Table("staff_assignment") {
    val id = long("id").autoIncrement()
    val staffSubject = text("staff_subject")
    val branchId = long("branch_id")
    val validFrom = pgDate("valid_from")
    val validTo = pgDate("valid_to")
    val role = text("role")
    override val primaryKey = PrimaryKey(id)
}

object Bookings : Table("booking") {
    val id = long("id").autoIncrement()
    val customerId = long("customer_id")
    val advisorId = long("advisor_id")
    val branchId = long("branch_id")
    val typeId = long("type_id")
    val period = tstzrange("period")
    val localDate = pgDate("local_date")
    val status = text("status").databaseGenerated()
    val version = integer("version").databaseGenerated()
    val holdExpiresAt = timestamptz("hold_expires_at").nullable()
    override val primaryKey = PrimaryKey(id)
}

object Outbox : Table("outbox") {
    val id = long("id").autoIncrement()
    val bookingId = long("booking_id")
    val event = text("event")
    val version = integer("version")
    val payload = jsonb("payload")
    val sentAt = timestamptz("sent_at").nullable()
    val attempts = integer("attempts").databaseGenerated()
    val nextAttemptAt = timestamptz("next_attempt_at").databaseGenerated()
    override val primaryKey = PrimaryKey(id)
}

object Audit : Table("audit") {
    val id = long("id").autoIncrement()
    val bookingId = long("booking_id")
    val who = text("who")
    val what = text("what")
    override val primaryKey = PrimaryKey(id)
}
