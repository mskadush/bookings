package booking

import org.jetbrains.exposed.v1.core.Table

// Table objects. The migrations own the schema; these objects only describe it. Column-type helpers live in PgType.kt, ExposedJavaTime.kt, ExposedJson.kt and PgRanges.kt.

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
