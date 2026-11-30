package booking.modules.booking.outbound.persistence

import booking.models.AdvisorId
import booking.models.BranchId
import booking.models.OpeningSpan
import booking.models.Shift
import booking.models.ShiftId
import booking.modules.booking.domain.models.ShiftKind
import booking.modules.booking.domain.models.Span
import booking.modules.booking.outbound.persistence.models.AdvisorShifts
import booking.modules.booking.outbound.persistence.models.Advisors
import booking.modules.booking.outbound.persistence.models.OpeningHours
import booking.platform.infrastructure.persistence.columns.overlaps
import io.ktor.http.HttpStatusCode
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertReturning
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import za.skadush.framework.models.ModulithException
import za.skadush.framework.models.PageWindow

/**
 * Replaces the opening spans inside the window from the earliest start to the latest end of [spans], which are
 * sorted and do not overlap. A stored span that crosses the window's edge keeps the part outside it. Every write here
 * needs the exclusive branch lock.
 */
fun BranchTx.putOpeningHours(spans: List<Span>): Span {
    requireExclusive()
    val window = Span(spans.first().start, spans.last().end)
    val branch = branchId.value
    val crossing = OpeningHours.select(OpeningHours.period)
        .where { (OpeningHours.branchId eq branch) and (OpeningHours.period overlaps window) }
        .map { it[OpeningHours.period] }
    OpeningHours.deleteWhere { (OpeningHours.branchId eq branch) and (OpeningHours.period overlaps window) }
    val kept = crossing.flatMap { old ->
        listOfNotNull(
            if (old.start < window.start) Span(old.start, window.start) else null,
            if (old.end > window.end) Span(window.end, old.end) else null,
        )
    }
    (kept + spans).forEach { span ->
        OpeningHours.insert {
            it[OpeningHours.branchId] = branch
            it[period] = span
        }
    }
    return window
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

private fun openingsIn(branchId: BranchId, span: Span) =
    OpeningHours.selectAll().where { (OpeningHours.branchId eq branchId.value) and (OpeningHours.period overlaps span) }

/** How many opening spans of the branch overlap [span]. */
fun ReadTx.countOpeningSpans(branchId: BranchId, span: Span): Long = openingsIn(branchId, span).count()

/** One page of the opening spans of a branch that overlap [span], oldest first. */
fun ReadTx.openingSpans(branchId: BranchId, span: Span, window: PageWindow): List<OpeningSpan> =
    openingsIn(branchId, span)
        .orderBy(OpeningHours.period to SortOrder.ASC, OpeningHours.id to SortOrder.ASC)
        .window(window)
        .map {
            val period = it[OpeningHours.period]
            OpeningSpan("${period.start}", "${period.end}")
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
