package booking.modules.booking.domain

import booking.models.AppointmentType
import booking.models.AppointmentTypeId
import booking.models.BranchId
import booking.models.BranchSummary
import booking.models.SkillId
import booking.modules.booking.domain.models.FreeDay
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.outbound.persistence.appointmentType
import booking.modules.booking.outbound.persistence.appointmentTypes
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.branchesWithSkill
import booking.modules.booking.outbound.persistence.countAppointmentTypes
import booking.modules.booking.outbound.persistence.countBranchesWithSkill
import booking.modules.booking.outbound.persistence.loadDay
import booking.modules.booking.outbound.persistence.page
import booking.modules.booking.outbound.persistence.reading
import booking.platform.infrastructure.persistence.Db
import za.skadush.framework.context.RequestContext
import za.skadush.framework.models.PageResponse
import za.skadush.framework.models.SortSpec
import java.time.Clock
import java.time.Duration
import java.time.LocalDate

/** What a customer can pick from: services, branches that offer one, and the free times of a day. */
class AvailabilityService(private val db: Db, private val clock: Clock, private val access: StaffAccessService) {
    /** One page of the appointment types, by name. */
    suspend fun types(ctx: RequestContext, page: Int?, size: Int?): PageResponse<AppointmentType> {
        access.ensure(ctx, Operations.TypesList)

        return db.page(page, size, SortSpec.asc("name"), { appointmentTypes(it) }, { countAppointmentTypes() })
    }

    /** One page of the branches with an active advisor who holds [skill], by name. */
    suspend fun branches(ctx: RequestContext, skill: SkillId, page: Int?, size: Int?): PageResponse<BranchSummary> {
        access.ensure(ctx, Operations.BranchesList)

        return db.page(
            page, size, SortSpec.asc("name"), { branchesWithSkill(skill, it) }, { countBranchesWithSkill(skill) },
        )
    }

    /** The free start times of [typeId] at [branchId] on [day], in the branch's zone. */
    // TODO: MS - We need to discuss where it's required to lock at a whole function level vs minimal locking. when we do this, it should be done after a survey of all locking patterns
    suspend fun freeTimes(ctx: RequestContext, branchId: BranchId, typeId: AppointmentTypeId, day: LocalDate): FreeDay {
        access.ensure(ctx, Operations.BranchFree, branchId)

        return db.reading {
            val type = appointmentType(typeId)
            val branch = branchInfo(branchId)
            val data = loadDay(branchId, type.skillId, branch, day)
            FreeDay(branch.zone, data.freeStarts(Duration.ofMinutes(type.durationMinutes.toLong()), clock.instant()))
        }
    }
}
