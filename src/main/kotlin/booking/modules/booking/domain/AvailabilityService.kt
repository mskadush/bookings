package booking.modules.booking.domain

import booking.models.AppointmentType
import booking.models.AppointmentTypeId
import booking.models.BranchId
import booking.models.BranchSummary
import booking.models.SkillId
import booking.modules.booking.domain.models.FreeTimes
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.domain.models.Span
import booking.modules.booking.outbound.persistence.appointmentType
import booking.modules.booking.outbound.persistence.appointmentTypes
import booking.modules.booking.outbound.persistence.branchInfo
import booking.modules.booking.outbound.persistence.branchesWithSkill
import booking.modules.booking.outbound.persistence.countAppointmentTypes
import booking.modules.booking.outbound.persistence.countBranchesWithSkill
import booking.modules.booking.outbound.persistence.loadWindow
import booking.modules.booking.outbound.persistence.page
import booking.modules.booking.outbound.persistence.reading
import booking.platform.infrastructure.persistence.Db
import za.skadush.framework.context.RequestContext
import za.skadush.framework.models.PageResponse
import za.skadush.framework.models.SortSpec
import java.time.Clock
import java.time.Duration

/** What a customer can pick from: services, branches that offer one, and the free times of a window. */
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

    /**
     * The free start times of [typeId] at [branchId] inside [window], as UTC instants.
     *
     * Takes no lock: a read shows a snapshot, and the confirm re-checks the slot under the branch lock.
     */
    suspend fun freeTimes(ctx: RequestContext, branchId: BranchId, typeId: AppointmentTypeId, window: Span): FreeTimes {
        access.ensure(ctx, Operations.BranchFree, branchId)

        return db.reading {
            val type = appointmentType(typeId)
            val branch = branchInfo(branchId)
            val data = loadWindow(branchId, type.skillId, branch, window)
            val duration = Duration.ofMinutes(type.durationMinutes.toLong())
            FreeTimes(data.freeStarts(duration, clock.instant(), window))
        }
    }
}
