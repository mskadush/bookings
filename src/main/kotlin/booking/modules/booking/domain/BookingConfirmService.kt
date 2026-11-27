package booking.modules.booking.domain

import booking.models.AdvisorId
import booking.models.AppointmentType
import booking.models.AppointmentTypeId
import booking.models.Booking
import booking.models.BookingId
import booking.models.CustomerId
import booking.modules.booking.domain.models.BranchInfo
import booking.modules.booking.domain.models.DayData
import booking.modules.booking.domain.models.Span
import booking.modules.booking.inbound.http.models.ConfirmRequest
import booking.modules.booking.outbound.events.record
import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.LockMode
import booking.modules.booking.outbound.persistence.appointmentType
import booking.modules.booking.outbound.persistence.booking
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.inBranchTx
import booking.modules.booking.outbound.persistence.loadDay
import booking.modules.booking.outbound.persistence.models.Bookings
import booking.modules.booking.outbound.persistence.models.Customers
import booking.platform.infrastructure.persistence.Db
import booking.platform.infrastructure.persistence.Violation
import booking.platform.infrastructure.persistence.attempt
import booking.platform.infrastructure.persistence.violation
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.insertReturning
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import za.skadush.framework.context.RequestContext
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

private const val NEARBY = 5

/**
 * The confirm transaction, in the spec's order.
 *
 * Branch FOR SHARE, customer FOR UPDATE, checks, insert, outbox and audit, then NOTIFY on commit.
 */
fun Db.confirm(clock: Clock, ctx: RequestContext, email: String, req: ConfirmRequest): Booking =
    inBranchTx(req.branchId, LockMode.SHARED) {
        val start = Instant.parse(req.start)
        val type = appointmentType(req.typeId)
        val customerId = lockCustomer(ctx.userId, email)
        val branch = branchInfo(branchId)
        val day = loadDay(branchId, type.skillId, branch, start.atZone(branch.zone).toLocalDate())
        val slot = Span(start, start.plus(Duration.ofMinutes(type.durationMinutes.toLong())))
        val existing = Bookings.selectAll()
            .where {
                (Bookings.customerId eq customerId.value) and (Bookings.localDate eq day.day) and
                    (Bookings.status neq "CANCELLED")
            }
            .firstOrNull()?.booking()
        if (existing != null) {
            replayOrRefuse(existing, req, slot)
        } else {
            val now = clock.instant()
            day.rejection(slot, now)?.let { throw conflict(it) }
            val booking = day.freeAdvisors(slot)
                .firstNotNullOfOrNull { tryInsert(customerId, it, type.id, slot, day.day) }
                ?: throw conflict("slot_taken", nearbyTimes(type, branch, day, start, now))
            record(booking.id, "CONFIRMED", booking.version, "customer:$customerId")
            booking
        }
    }

// Reloaded: the winner of the race has committed since the first read.
private fun BranchTx.nearbyTimes(
    type: AppointmentType,
    branch: BranchInfo,
    day: DayData,
    start: Instant,
    now: Instant,
) = loadDay(branchId, type.skillId, branch, day.day)
    .freeStarts(Duration.ofMinutes(type.durationMinutes.toLong()), now)
    .nearest(start, NEARBY)

private fun replayOrRefuse(existing: Booking, req: ConfirmRequest, slot: Span): Booking =
    if (existing.branchId == req.branchId && existing.typeId == req.typeId && existing.start == slot.start.toString()) {
        existing
    } else {
        throw conflict("one_booking_per_day")
    }

// The customer row is created on first sight, then locked: one confirm per customer at a time.
private fun lockCustomer(subject: String, email: String): CustomerId {
    Customers.insertIgnore {
        it[externalSubject] = subject
        it[Customers.email] = email
    }
    return Customers.select(Customers.id).where { Customers.externalSubject eq subject }
        .forUpdate(ForUpdateOption.ForUpdate).single()[Customers.id].let { CustomerId(it) }
}

// A savepoint lets the next advisor be tried after a clash aborts the statement.
private fun BranchTx.tryInsert(
    customerId: CustomerId,
    advisorId: AdvisorId,
    typeId: AppointmentTypeId,
    slot: Span,
    day: LocalDate,
): Booking? = try {
    val id = attempt {
        Bookings.insertReturning(listOf(Bookings.id)) {
            it[Bookings.customerId] = customerId.value
            it[Bookings.advisorId] = advisorId.value
            it[Bookings.branchId] = this@tryInsert.branchId.value
            it[Bookings.typeId] = typeId.value
            it[period] = slot
            it[localDate] = day
        }.single()[Bookings.id]
    }
    Booking(BookingId(id), branchId, advisorId, typeId, "${slot.start}", "${slot.end}", "$day", "CONFIRMED", 1)
} catch (e: ExposedSQLException) {
    when (e.violation) {
        Violation.OVERLAP -> null
        Violation.UNIQUE -> throw conflict("one_booking_per_day", cause = e)
        else -> throw e
    }
}
