package booking.modules.booking.outbound.persistence.models

import booking.platform.infrastructure.persistence.columns.jsonb
import booking.platform.infrastructure.persistence.columns.pgDate
import booking.platform.infrastructure.persistence.columns.timestamptz
import booking.platform.infrastructure.persistence.columns.tstzrange
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.java.javaUUID

object Customers : Table("customer") {
    val id = javaUUID("id").databaseGenerated()
    val externalSubject = text("external_subject")
    val email = text("email")
    override val primaryKey = PrimaryKey(id)
}

object StaffAssignments : Table("staff_assignment") {
    val id = javaUUID("id").databaseGenerated()
    val staffSubject = text("staff_subject")
    val branchId = javaUUID("branch_id")
    val validFrom = pgDate("valid_from")
    val validTo = pgDate("valid_to")
    val permissionSet = text("permission_set")
    override val primaryKey = PrimaryKey(id)
}

object Bookings : Table("booking") {
    val id = javaUUID("id").databaseGenerated()
    val customerId = javaUUID("customer_id")
    val advisorId = javaUUID("advisor_id")
    val branchId = javaUUID("branch_id")
    val typeId = javaUUID("type_id")
    val period = tstzrange("period")
    val localDate = pgDate("local_date")
    val status = text("status").databaseGenerated()
    val version = integer("version").databaseGenerated()
    override val primaryKey = PrimaryKey(id)
}

object Outbox : Table("outbox") {
    val id = javaUUID("id").databaseGenerated()
    val bookingId = javaUUID("booking_id")
    val event = text("event")
    val version = integer("version")
    val payload = jsonb("payload")
    val sentAt = timestamptz("sent_at").nullable()
    val attempts = integer("attempts").databaseGenerated()
    val nextAttemptAt = timestamptz("next_attempt_at").databaseGenerated()
    override val primaryKey = PrimaryKey(id)
}

object Audit : Table("audit") {
    val id = javaUUID("id").databaseGenerated()
    val bookingId = javaUUID("booking_id")
    val who = text("who")
    val what = text("what")
    override val primaryKey = PrimaryKey(id)
}
