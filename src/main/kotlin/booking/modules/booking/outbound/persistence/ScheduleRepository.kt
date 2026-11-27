package booking.modules.booking.outbound.persistence

import booking.models.Advisor
import booking.models.AdvisorId
import booking.models.BranchId
import booking.models.Closure
import booking.models.ClosureId
import booking.models.Shift
import booking.models.ShiftId
import booking.models.SkillId
import booking.modules.booking.domain.models.Hours
import booking.modules.booking.domain.models.ShiftKind
import booking.modules.booking.domain.models.Span
import booking.modules.booking.outbound.persistence.models.AdvisorShifts
import booking.modules.booking.outbound.persistence.models.AdvisorSkills
import booking.modules.booking.outbound.persistence.models.Advisors
import booking.modules.booking.outbound.persistence.models.Closures
import booking.modules.booking.outbound.persistence.models.OpeningHours
import booking.platform.infrastructure.ktor.notFound
import booking.platform.infrastructure.persistence.columns.overlaps
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.insertReturning
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.upsert
import java.time.DayOfWeek

/** Sets one weekday's hours. Every write here needs the exclusive branch lock. */
fun BranchTx.putOpeningHours(day: DayOfWeek, hours: Hours) {
    requireExclusive()
    OpeningHours.upsert(OpeningHours.branchId, OpeningHours.dayOfWeek) {
        it[branchId] = this@putOpeningHours.branchId.value
        it[dayOfWeek] = day.value
        it[openTime] = hours.open
        it[closeTime] = hours.close
    }
}

/** Adds a closure and returns its id. */
fun BranchTx.addClosure(span: Span, reason: String): ClosureId {
    requireExclusive()
    return Closures.insertReturning(listOf(Closures.id)) {
        it[branchId] = this@addClosure.branchId.value
        it[period] = span
        it[Closures.reason] = reason
    }.single()[Closures.id].let { ClosureId(it) }
}

/** Removes a closure of this branch. */
fun BranchTx.removeClosure(closureId: ClosureId) {
    requireExclusive()
    val branch = branchId.value
    val rows = Closures.deleteWhere { (Closures.id eq closureId.value) and (Closures.branchId eq branch) }
    if (rows == 0) throw notFound("closure")
}

/** Adds a shift or leave for an advisor of this branch and returns its id. */
fun BranchTx.addShift(advisorId: AdvisorId, span: Span, kind: ShiftKind): ShiftId {
    requireExclusive()
    advisorHere(advisorId)
    return AdvisorShifts.insertReturning(listOf(AdvisorShifts.id)) {
        it[AdvisorShifts.advisorId] = advisorId.value
        it[period] = span
        it[AdvisorShifts.kind] = kind.name
    }.single()[AdvisorShifts.id].let { ShiftId(it) }
}

/** Removes a shift or leave of an advisor of this branch. */
fun BranchTx.removeShift(advisorId: AdvisorId, shiftId: ShiftId) {
    requireExclusive()
    advisorHere(advisorId)
    val advisor = advisorId.value
    val shift = shiftId.value
    val rows = AdvisorShifts.deleteWhere { (AdvisorShifts.id eq shift) and (AdvisorShifts.advisorId eq advisor) }
    if (rows == 0) throw notFound("shift")
}

/** Gives an advisor of this branch a skill. Repeating it is fine. */
fun BranchTx.grantSkill(advisorId: AdvisorId, skillId: SkillId) {
    requireExclusive()
    advisorHere(advisorId)
    AdvisorSkills.insertIgnore {
        it[AdvisorSkills.advisorId] = advisorId.value
        it[AdvisorSkills.skillId] = skillId.value
    }
}

/** Takes a skill from an advisor of this branch. */
fun BranchTx.revokeSkill(advisorId: AdvisorId, skillId: SkillId) {
    requireExclusive()
    advisorHere(advisorId)
    val advisor = advisorId.value
    val skill = skillId.value
    AdvisorSkills.deleteWhere { (AdvisorSkills.advisorId eq advisor) and (AdvisorSkills.skillId eq skill) }
}

/** Switches an advisor of this branch on or off. */
fun BranchTx.setActive(advisorId: AdvisorId, active: Boolean) {
    requireExclusive()
    advisorHere(advisorId)
    Advisors.update({ Advisors.id eq advisorId.value }) { it[Advisors.active] = active }
}

private fun BranchTx.advisorHere(advisorId: AdvisorId) {
    val found = Advisors.select(Advisors.id)
        .where { (Advisors.id eq advisorId.value) and (Advisors.branchId eq branchId.value) }
        .empty()
    if (found) throw notFound("advisor")
}

/** The closures of a branch that overlap [window], oldest first. */
fun ReadTx.closures(branchId: BranchId, window: Span): List<Closure> = Closures.selectAll()
    .where { (Closures.branchId eq branchId.value) and (Closures.period overlaps window) }
    .orderBy(Closures.period to SortOrder.ASC, Closures.id to SortOrder.ASC)
    .map {
        val span = it[Closures.period]
        Closure(ClosureId(it[Closures.id]), "${span.start}", "${span.end}", it[Closures.reason])
    }

/** The advisors of a branch with their skills. */
fun ReadTx.advisorsOf(branchId: BranchId): List<Advisor> {
    val advisors = Advisors.selectAll().where { Advisors.branchId eq branchId.value }.orderBy(Advisors.id).toList()
    val skills = AdvisorSkills.selectAll()
        .where { AdvisorSkills.advisorId inList advisors.map { it[Advisors.id] } }
        .orderBy(AdvisorSkills.skillId)
        .groupBy({ it[AdvisorSkills.advisorId] }, { SkillId(it[AdvisorSkills.skillId]) })
    return advisors.map {
        Advisor(
            AdvisorId(it[Advisors.id]), it[Advisors.staffSubject], it[Advisors.active],
            skills[it[Advisors.id]].orEmpty(),
        )
    }
}

/** The shifts and leave of one advisor of the branch that overlap [window]. */
fun ReadTx.shiftsOf(branchId: BranchId, advisorId: AdvisorId, window: Span): List<Shift> {
    val here = (Advisors.id eq advisorId.value) and (Advisors.branchId eq branchId.value)
    if (Advisors.selectAll().where { here }.empty()) throw notFound("advisor")
    return AdvisorShifts.selectAll()
        .where { (AdvisorShifts.advisorId eq advisorId.value) and (AdvisorShifts.period overlaps window) }
        .orderBy(AdvisorShifts.period to SortOrder.ASC, AdvisorShifts.id to SortOrder.ASC)
        .map {
            val span = it[AdvisorShifts.period]
            Shift(ShiftId(it[AdvisorShifts.id]), it[AdvisorShifts.kind], "${span.start}", "${span.end}")
        }
}
