package booking.modules.booking.outbound.persistence.models

import booking.platform.infrastructure.persistence.columns.pgTime
import booking.platform.infrastructure.persistence.columns.tstzrange
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID

// Table objects. The migrations own the schema; these objects only describe it.
// Column-type helpers live in PgType.kt, ExposedJavaTime.kt, ExposedJson.kt and PgRanges.kt.

object Banks : Table("bank") {
    val id = javaUUID("id").databaseGenerated()
    val name = text("name")
    val bookingWindowDays = integer("booking_window_days").databaseGenerated()
    val minLeadMinutes = integer("min_lead_minutes").databaseGenerated()
    override val primaryKey = PrimaryKey(id)
}

object Branches : Table("branch") {
    val id = javaUUID("id").databaseGenerated()
    val bankId = javaUUID("bank_id")
    val name = text("name")
    val timeZone = text("time_zone")
    override val primaryKey = PrimaryKey(id)
}

object OpeningHours : Table("opening_hours") {
    val branchId = javaUUID("branch_id")
    val dayOfWeek = integer("day_of_week")
    val openTime = pgTime("open_time")
    val closeTime = pgTime("close_time")
    override val primaryKey = PrimaryKey(branchId, dayOfWeek)
}

object Closures : Table("closure") {
    val id = javaUUID("id").databaseGenerated()
    val branchId = javaUUID("branch_id")
    val period = tstzrange("period")
    val reason = text("reason").databaseGenerated()
    override val primaryKey = PrimaryKey(id)
}

object Advisors : Table("advisor") {
    val id = javaUUID("id").databaseGenerated()
    val branchId = javaUUID("branch_id")
    val staffSubject = text("staff_subject")
    val active = bool("active").databaseGenerated()
    override val primaryKey = PrimaryKey(id)
}

object AdvisorSkills : Table("advisor_skill") {
    val advisorId = javaUUID("advisor_id")
    val skillId = javaUUID("skill_id")
    override val primaryKey = PrimaryKey(advisorId, skillId)
}

object AdvisorShifts : Table("advisor_shift") {
    val id = javaUUID("id").databaseGenerated()
    val advisorId = javaUUID("advisor_id")
    val period = tstzrange("period")
    val kind = text("kind")
    override val primaryKey = PrimaryKey(id)
}

object AppointmentTypes : Table("appointment_type") {
    val id = javaUUID("id").databaseGenerated()
    val name = text("name")
    val durationMinutes = integer("duration_minutes")
    val skillId = javaUUID("skill_id")
    override val primaryKey = PrimaryKey(id)
}
