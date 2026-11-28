package booking.modules.booking.outbound.persistence

import booking.models.AdvisorId
import booking.models.BranchId
import booking.models.Closure
import booking.models.ClosureId
import booking.models.Shift
import booking.models.ShiftId
import booking.modules.booking.domain.models.Hours
import booking.modules.booking.domain.models.ShiftKind
import booking.modules.booking.domain.models.Span
import booking.modules.booking.outbound.persistence.models.AdvisorShifts
import booking.modules.booking.outbound.persistence.models.Advisors
import booking.modules.booking.outbound.persistence.models.Closures
import booking.modules.booking.outbound.persistence.models.OpeningHours
import booking.platform.infrastructure.persistence.columns.overlaps
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertReturning
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert
import za.skadush.framework.models.ModulithException
import za.skadush.framework.models.PageWindow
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
    if (rows == 0) {
        throw ModulithException(
            statusCode = HttpStatusCode.Conflict,
            errorCode = "closure_not_found",
            displayMessage = "That closure does not exist at this branch.",
            message = "No closure row matched the id and branch on delete",
        )
    }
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
    if (rows == 0) {
        throw ModulithException(
            statusCode = HttpStatusCode.Conflict,
            errorCode = "shift_not_found",
            displayMessage = "That shift does not exist for this advisor.",
            message = "No shift row matched the id and advisor on delete",
        )
    }
}

private fun closuresIn(branchId: BranchId, span: Span) =
    Closures.selectAll().where { (Closures.branchId eq branchId.value) and (Closures.period overlaps span) }

/** How many closures of the branch overlap [span]. */
fun ReadTx.countClosures(branchId: BranchId, span: Span): Long = closuresIn(branchId, span).count()

/** One page of the closures of a branch that overlap [span], oldest first. */
fun ReadTx.closures(branchId: BranchId, span: Span, window: PageWindow): List<Closure> = closuresIn(branchId, span)
    .orderBy(Closures.period to SortOrder.ASC, Closures.id to SortOrder.ASC)
    .window(window)
    .map {
        val period = it[Closures.period]
        Closure(ClosureId(it[Closures.id]), "${period.start}", "${period.end}", it[Closures.reason])
    }

private fun ReadTx.shiftsIn(branchId: BranchId, advisorId: AdvisorId, span: Span): Query {
    val here = (Advisors.id eq advisorId.value) and (Advisors.branchId eq branchId.value)
    if (Advisors.selectAll().where { here }.empty()) {
        throw ModulithException(
            statusCode = HttpStatusCode.Conflict,
            errorCode = "advisor_not_found",
            displayMessage = "That advisor is not at this branch.",
            message = "Advisor id does not belong to the branch on shift list",
        )
    }
    return AdvisorShifts.selectAll()
        .where { (AdvisorShifts.advisorId eq advisorId.value) and (AdvisorShifts.period overlaps span) }
}

/** How many shifts and leave of the advisor overlap [span]; 409 `advisor_not_found` if the advisor is not here. */
fun ReadTx.countShifts(branchId: BranchId, advisorId: AdvisorId, span: Span): Long =
    shiftsIn(branchId, advisorId, span).count()

/** One page of the shifts and leave of one advisor of the branch that overlap [span]. */
fun ReadTx.shiftsOf(branchId: BranchId, advisorId: AdvisorId, span: Span, window: PageWindow): List<Shift> =
    shiftsIn(branchId, advisorId, span)
        .orderBy(AdvisorShifts.period to SortOrder.ASC, AdvisorShifts.id to SortOrder.ASC)
        .window(window)
        .map {
            val period = it[AdvisorShifts.period]
            Shift(ShiftId(it[AdvisorShifts.id]), it[AdvisorShifts.kind], "${period.start}", "${period.end}")
        }
}
