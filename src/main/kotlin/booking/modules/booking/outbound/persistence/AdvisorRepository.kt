package booking.modules.booking.outbound.persistence

import booking.models.Advisor
import booking.models.AdvisorId
import booking.models.BranchId
import booking.models.SkillId
import booking.modules.booking.outbound.persistence.models.AdvisorSkills
import booking.modules.booking.outbound.persistence.models.Advisors
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import za.skadush.framework.models.ModulithException
import za.skadush.framework.models.PageWindow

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

fun BranchTx.advisorHere(advisorId: AdvisorId) {
    val found = Advisors.select(Advisors.id)
        .where { (Advisors.id eq advisorId.value) and (Advisors.branchId eq branchId.value) }
        .empty()
    if (found) {
        throw ModulithException(
            statusCode = HttpStatusCode.Conflict,
            errorCode = "advisor_not_found",
            displayMessage = "That advisor is not at this branch.",
            message = "Advisor id does not belong to the locked branch",
        )
    }
}

/** How many advisors the branch has. */
fun ReadTx.countAdvisors(branchId: BranchId): Long =
    Advisors.selectAll().where { Advisors.branchId eq branchId.value }.count()

/** One page of the advisors of a branch with their skills. */
fun ReadTx.advisorsOf(branchId: BranchId, window: PageWindow): List<Advisor> {
    val advisors = Advisors.selectAll().where { Advisors.branchId eq branchId.value }.orderBy(Advisors.id)
        .window(window).toList()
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
