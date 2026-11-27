package booking.modules.booking.outbound.persistence

import booking.modules.booking.domain.models.Hours
import booking.modules.booking.domain.models.ShiftKind
import booking.modules.booking.domain.models.Span
import booking.modules.booking.outbound.persistence.models.AdvisorShifts
import booking.modules.booking.outbound.persistence.models.AdvisorSkills
import booking.modules.booking.outbound.persistence.models.Advisors
import booking.modules.booking.outbound.persistence.models.Closures
import booking.modules.booking.outbound.persistence.models.OpeningHours
import booking.platform.infrastructure.ktor.ApiError
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.insertReturning
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.upsert
import java.time.DayOfWeek
import java.util.UUID

/** Sets one weekday's hours. Every write here needs the exclusive branch lock. */
fun BranchTx.putOpeningHours(day: DayOfWeek, hours: Hours) {
    requireExclusive()
    OpeningHours.upsert(OpeningHours.branchId, OpeningHours.dayOfWeek) {
        it[branchId] = this@putOpeningHours.branchId
        it[dayOfWeek] = day.value
        it[openTime] = hours.open
        it[closeTime] = hours.close
    }
}

/** Adds a closure and returns its id. */
fun BranchTx.addClosure(span: Span, reason: String): UUID {
    requireExclusive()
    return Closures.insertReturning(listOf(Closures.id)) {
        it[branchId] = this@addClosure.branchId
        it[period] = span
        it[Closures.reason] = reason
    }.single()[Closures.id]
}

/** Removes a closure of this branch. */
fun BranchTx.removeClosure(closureId: UUID) {
    requireExclusive()
    val branch = branchId
    val rows = Closures.deleteWhere { (Closures.id eq closureId) and (Closures.branchId eq branch) }
    if (rows == 0) throw ApiError.notFound("closure")
}

/** Adds a shift or leave for an advisor of this branch and returns its id. */
fun BranchTx.addShift(advisorId: UUID, span: Span, kind: ShiftKind): UUID {
    requireExclusive()
    advisorHere(advisorId)
    return AdvisorShifts.insertReturning(listOf(AdvisorShifts.id)) {
        it[AdvisorShifts.advisorId] = advisorId
        it[period] = span
        it[AdvisorShifts.kind] = kind.name
    }.single()[AdvisorShifts.id]
}

/** Removes a shift or leave of an advisor of this branch. */
fun BranchTx.removeShift(advisorId: UUID, shiftId: UUID) {
    requireExclusive()
    advisorHere(advisorId)
    val rows = AdvisorShifts.deleteWhere { (AdvisorShifts.id eq shiftId) and (AdvisorShifts.advisorId eq advisorId) }
    if (rows == 0) throw ApiError.notFound("shift")
}

/** Gives an advisor of this branch a skill. Repeating it is fine. */
fun BranchTx.grantSkill(advisorId: UUID, skillId: UUID) {
    requireExclusive()
    advisorHere(advisorId)
    AdvisorSkills.insertIgnore {
        it[AdvisorSkills.advisorId] = advisorId
        it[AdvisorSkills.skillId] = skillId
    }
}

/** Takes a skill from an advisor of this branch. */
fun BranchTx.revokeSkill(advisorId: UUID, skillId: UUID) {
    requireExclusive()
    advisorHere(advisorId)
    AdvisorSkills.deleteWhere { (AdvisorSkills.advisorId eq advisorId) and (AdvisorSkills.skillId eq skillId) }
}

/** Switches an advisor of this branch on or off. */
fun BranchTx.setActive(advisorId: UUID, active: Boolean) {
    requireExclusive()
    advisorHere(advisorId)
    Advisors.update({ Advisors.id eq advisorId }) { it[Advisors.active] = active }
}

private fun BranchTx.advisorHere(advisorId: UUID) {
    val found = Advisors.select(Advisors.id)
        .where { (Advisors.id eq advisorId) and (Advisors.branchId eq branchId) }
        .empty()
    if (found) throw ApiError.notFound("advisor")
}
