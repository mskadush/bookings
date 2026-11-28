package booking.modules.booking.domain.models

import za.skadush.framework.authz.Permission
import za.skadush.framework.authz.PermissionId

/** The permissions staff permission sets hold; each refusal carries its own error code. */
object Permissions {
    val BookingChange = Permission(PermissionId("booking.change"), "forbidden_booking_change")
    val CalendarRead = Permission(PermissionId("calendar.read"), "forbidden_calendar_read")
    val ScheduleRead = Permission(PermissionId("schedule.read"), "forbidden_schedule_read")
    val ScheduleWrite = Permission(PermissionId("schedule.write"), "forbidden_schedule_write")
}
