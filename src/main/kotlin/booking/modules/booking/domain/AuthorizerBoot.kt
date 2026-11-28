package booking.modules.booking.domain

import booking.models.PermissionSet
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.outbound.persistence.ReadTx
import booking.modules.booking.outbound.persistence.applyOnce
import booking.modules.booking.outbound.persistence.catalogueOperationIds
import booking.modules.booking.outbound.persistence.defineOperation
import booking.modules.booking.outbound.persistence.definePermission
import booking.modules.booking.outbound.persistence.grant
import booking.modules.booking.outbound.persistence.inTx
import booking.platform.infrastructure.persistence.Db
import io.ktor.http.HttpStatusCode
import za.skadush.framework.models.ModulithException

/** A seed block: its id is recorded once it has run, so its content is never edited afterwards. */
class SeedBlock(val id: String, val run: ReadTx.() -> Unit)

// TODO: MS - Let's move SEED_BLOCKS to a file
// Append-only. A new capability is a new block at the end; a block that has shipped is never changed.
private val SEED_BLOCKS = listOf(
    SeedBlock("2026-11-27-initial-permission-sets") {
        definePermission("booking.change", "forbidden_booking_change", "Cancel or finish bookings of the branch")
        definePermission("calendar.read", "forbidden_calendar_read", "Read the calendar and live events of the branch")
        definePermission("schedule.read", "forbidden_schedule_read", "Read the schedule of the branch")
        definePermission("schedule.write", "forbidden_schedule_write", "Change the schedule of the branch")
        for (p in listOf("booking.change", "calendar.read")) grant(PermissionSet("staff"), p)
        for (p in listOf("booking.change", "calendar.read", "schedule.read", "schedule.write")) grant(PermissionSet("manager"), p)
        val routes = mapOf(
            "types.list" to null, "branches.list" to null, "branches.free" to null, "bookings.confirm" to null,
            "bookings.cancel" to null, "bookings.reschedule" to null, "staff.me" to null,
            "staff.bookings.cancel" to "booking.change", "staff.bookings.status" to "booking.change",
            "staff.calendar.read" to "calendar.read", "staff.events.stream" to "calendar.read",
            "schedule.hours.put" to "schedule.write", "schedule.closures.create" to "schedule.write",
            "schedule.closures.delete" to "schedule.write", "schedule.closures.list" to "schedule.read",
            "schedule.advisors.list" to "schedule.read", "schedule.shifts.list" to "schedule.read",
            "schedule.shifts.create" to "schedule.write", "schedule.shifts.delete" to "schedule.write",
            "schedule.skills.put" to "schedule.write", "schedule.skills.delete" to "schedule.write",
            "schedule.active.put" to "schedule.write",
        )
        for ((id, permission) in routes) defineOperation(id, permission, id)
    },
)

private fun uncatalogued(missing: List<String>) = ModulithException(
    displayMessage = "Server configuration error.",
    message = "Declared operations have no catalogue row",
    statusCode = HttpStatusCode.InternalServerError,
    errorCode = "operations_not_catalogued",
    metadata = mapOf("operations" to missing.joinToString(",")),
)

/** Seeds the authorizer catalogue once, then refuses to boot if a declared operation has no catalogue row. */
class AuthorizerBoot(private val db: Db) {
    /** Runs every seed block not yet in the ledger, then checks the catalogue covers [Operations.all]. */
    fun boot() {
        db.inTx {
            for (block in SEED_BLOCKS) applyOnce(block.id, block.run)
            val missing = Operations.all.map { it.id } - catalogueOperationIds()
            if (missing.isNotEmpty()) throw uncatalogued(missing)
        }
    }
}
