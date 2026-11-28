package booking.modules.booking.outbound.persistence

import booking.models.AdvisorId
import booking.models.AppointmentType
import booking.models.AppointmentTypeId
import booking.models.BranchId
import booking.models.BranchSummary
import booking.models.SkillId
import booking.modules.booking.domain.models.AdvisorDay
import booking.modules.booking.domain.models.BranchInfo
import booking.modules.booking.domain.models.DayData
import booking.modules.booking.domain.models.Hours
import booking.modules.booking.domain.models.Rules
import booking.modules.booking.domain.models.Span
import booking.modules.booking.outbound.persistence.models.AdvisorShifts
import booking.modules.booking.outbound.persistence.models.AdvisorSkills
import booking.modules.booking.outbound.persistence.models.Advisors
import booking.modules.booking.outbound.persistence.models.AppointmentTypes
import booking.modules.booking.outbound.persistence.models.Banks
import booking.modules.booking.outbound.persistence.models.Bookings
import booking.modules.booking.outbound.persistence.models.Branches
import booking.modules.booking.outbound.persistence.models.Closures
import booking.modules.booking.outbound.persistence.models.OpeningHours
import booking.platform.infrastructure.persistence.columns.overlaps
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.exists
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import za.skadush.framework.models.ModulithException
import za.skadush.framework.models.PageWindow
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

private class ShiftRow(val advisorId: AdvisorId, val kind: String, val span: Span)

fun ResultRow.type() = AppointmentType(
    AppointmentTypeId(this[AppointmentTypes.id]),
    this[AppointmentTypes.name],
    this[AppointmentTypes.durationMinutes],
    SkillId(this[AppointmentTypes.skillId]),
)

// Advisors of a table's rows who hold the skill asked for; the caller filters branch, skill and activity.
private fun Table.withSkilledAdvisor(advisor: Column<UUID>) =
    join(Advisors, JoinType.INNER, advisor, Advisors.id)
        .join(AdvisorSkills, JoinType.INNER, Advisors.id, AdvisorSkills.advisorId)

/** The zone and rules of a branch, or 404. Runs inside a transaction. */
fun ReadTx.branchInfo(branchId: BranchId): BranchInfo =
    Branches.join(Banks, JoinType.INNER, Branches.bankId, Banks.id)
        .select(Branches.timeZone, Banks.bookingWindowDays, Banks.minLeadMinutes)
        .where { Branches.id eq branchId.value }
        .firstOrNull()
        ?.let {
            val lead = Duration.ofMinutes(it[Banks.minLeadMinutes].toLong())
            BranchInfo(ZoneId.of(it[Branches.timeZone]), Rules(it[Banks.bookingWindowDays], lead))
        } ?: throw ModulithException(
            statusCode = HttpStatusCode.Conflict,
            errorCode = "branch_not_found",
            displayMessage = "That branch does not exist.",
            message = "Branch row to read the rules from was not found",
        )

/** How many appointment types there are. */
fun ReadTx.countAppointmentTypes(): Long = AppointmentTypes.selectAll().count()

/** One page of the appointment types by name. */
fun ReadTx.appointmentTypes(window: PageWindow): List<AppointmentType> =
    AppointmentTypes.selectAll().orderBy(AppointmentTypes.name to SortOrder.ASC, AppointmentTypes.id to SortOrder.ASC)
        .window(window).map { it.type() }

/** The appointment type, or 422. Runs inside a transaction. */
fun ReadTx.appointmentType(id: AppointmentTypeId): AppointmentType =
    AppointmentTypes.selectAll().where { AppointmentTypes.id eq id.value }.firstOrNull()?.type()
        ?: throw ModulithException(
            statusCode = HttpStatusCode.Conflict,
            errorCode = "unknown_type",
            displayMessage = "That appointment type does not exist.",
            message = "Appointment type id matches no row",
        )

/** Reads the inputs of one branch, skill and local day. Runs inside a transaction. */
fun ReadTx.loadDay(branchId: BranchId, skillId: SkillId, branch: BranchInfo, day: LocalDate): DayData {
    // The local day as a UTC span: midnight to midnight in the branch's zone (23 or 25 hours on clock-change days).
    val dayStart = day.atStartOfDay(branch.zone).toInstant()
    val dayEnd = day.plusDays(1).atStartOfDay(branch.zone).toInstant()
    val window = Span(dayStart, dayEnd)

    // Opening hours for this weekday; null means the branch is shut all day.
    val hours = OpeningHours.selectAll()
        .where { (OpeningHours.branchId eq branchId.value) and (OpeningHours.dayOfWeek eq day.dayOfWeek.value) }
        .firstOrNull()
        ?.let { Hours(it[OpeningHours.openTime], it[OpeningHours.closeTime]) }

    // Closures that touch any part of the day.
    val closures = Closures.select(Closures.period)
        .where { (Closures.branchId eq branchId.value) and (Closures.period overlaps window) }
        .map { it[Closures.period] }

    // Who can take this appointment: active advisors at the branch who hold the skill. Reused below as the filter.
    val skilled = (Advisors.branchId eq branchId.value) and (Advisors.active eq true) and
        (AdvisorSkills.skillId eq skillId.value)

    // Their ids. The order decides which free advisor gets a booking.
    val ids = Advisors.join(AdvisorSkills, JoinType.INNER, Advisors.id, AdvisorSkills.advisorId)
        .select(Advisors.id)
        .where { skilled }
        .orderBy(Advisors.id)
        .map { AdvisorId(it[Advisors.id]) }

    // Their shifts and leave that overlap the day.
    val shifts = AdvisorShifts.withSkilledAdvisor(AdvisorShifts.advisorId)
        .select(AdvisorShifts.advisorId, AdvisorShifts.kind, AdvisorShifts.period)
        .where { skilled and (AdvisorShifts.period overlaps window) }
        .map { ShiftRow(AdvisorId(it[AdvisorShifts.advisorId]), it[AdvisorShifts.kind], it[AdvisorShifts.period]) }

    // Their live bookings that overlap the day (cancelled ones free the time).
    val booked = Bookings.withSkilledAdvisor(Bookings.advisorId)
        .select(Bookings.advisorId, Bookings.period)
        .where { skilled and (Bookings.status neq "CANCELLED") and (Bookings.period overlaps window) }
        .map { AdvisorId(it[Bookings.advisorId]) to it[Bookings.period] }

    // One AdvisorDay per advisor: the rows above split into shifts, leave and bookings.
    val advisors = ids.map { id ->
        val mine = shifts.filter { it.advisorId == id }
        AdvisorDay(
            id = id,
            shifts = mine.filter { it.kind == "SHIFT" }.map { it.span },
            leave = mine.filter { it.kind == "LEAVE" }.map { it.span },
            booked = booked.filter { it.first == id }.map { it.second },
        )
    }

    return DayData(branch.zone, day, branch.rules, hours, closures, advisors)
}

private fun withSkill(skillId: SkillId): Query {
    val staffed = Advisors.join(AdvisorSkills, JoinType.INNER, Advisors.id, AdvisorSkills.advisorId)
        .select(Advisors.id)
        .where {
            (Advisors.branchId eq Branches.id) and (Advisors.active eq true) and
                (AdvisorSkills.skillId eq skillId.value)
        }
    return Branches.selectAll().where { exists(staffed) }
}

/** How many branches have an active advisor who holds the skill. */
fun ReadTx.countBranchesWithSkill(skillId: SkillId): Long = withSkill(skillId).count()

/** One page of the branches with at least one active advisor who holds the skill, by name. */
fun ReadTx.branchesWithSkill(skillId: SkillId, window: PageWindow): List<BranchSummary> = withSkill(skillId)
    .orderBy(Branches.name to SortOrder.ASC, Branches.id to SortOrder.ASC)
    .window(window)
    .map { BranchSummary(BranchId(it[Branches.id]), it[Branches.name]) }
