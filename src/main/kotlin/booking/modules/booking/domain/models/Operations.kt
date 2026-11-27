package booking.modules.booking.domain.models

/** Every route, declared once. Boot refuses to start if one has no catalogue row. */
object Operations {
    val TypesList = BookingOperation("types.list", null)
    val BranchesList = BookingOperation("branches.list", null)
    val BranchFree = BookingOperation("branches.free", null)
    val BookingConfirm = BookingOperation("bookings.confirm", null)
    val BookingCancel = BookingOperation("bookings.cancel", null)
    val BookingReschedule = BookingOperation("bookings.reschedule", null)
    val StaffMe = BookingOperation("staff.me", null)
    val StaffBookingCancel = BookingOperation("staff.bookings.cancel", Permissions.BookingChange)
    val StaffBookingStatus = BookingOperation("staff.bookings.status", Permissions.BookingChange)
    val StaffCalendarRead = BookingOperation("staff.calendar.read", Permissions.CalendarRead)
    val StaffEventsStream = BookingOperation("staff.events.stream", Permissions.CalendarRead)
    val HoursPut = BookingOperation("schedule.hours.put", Permissions.ScheduleWrite)
    val ClosureCreate = BookingOperation("schedule.closures.create", Permissions.ScheduleWrite)
    val ClosureDelete = BookingOperation("schedule.closures.delete", Permissions.ScheduleWrite)
    val ClosureList = BookingOperation("schedule.closures.list", Permissions.ScheduleRead)
    val AdvisorList = BookingOperation("schedule.advisors.list", Permissions.ScheduleRead)
    val ShiftList = BookingOperation("schedule.shifts.list", Permissions.ScheduleRead)
    val ShiftCreate = BookingOperation("schedule.shifts.create", Permissions.ScheduleWrite)
    val ShiftDelete = BookingOperation("schedule.shifts.delete", Permissions.ScheduleWrite)
    val SkillPut = BookingOperation("schedule.skills.put", Permissions.ScheduleWrite)
    val SkillDelete = BookingOperation("schedule.skills.delete", Permissions.ScheduleWrite)
    val ActivePut = BookingOperation("schedule.active.put", Permissions.ScheduleWrite)

    val all: List<BookingOperation> = listOf(
        TypesList, BranchesList, BranchFree, BookingConfirm, BookingCancel, BookingReschedule, StaffMe,
        StaffBookingCancel, StaffBookingStatus, StaffCalendarRead, StaffEventsStream, HoursPut, ClosureCreate,
        ClosureDelete, ClosureList, AdvisorList, ShiftList, ShiftCreate, ShiftDelete, SkillPut, SkillDelete,
        ActivePut,
    )
}
