package booking

import booking.modules.booking.domain.AdvisorService
import booking.modules.booking.domain.AuthorizerBoot
import booking.modules.booking.domain.AvailabilityService
import booking.modules.booking.domain.BookingChangeService
import booking.modules.booking.domain.BookingConfirmService
import booking.modules.booking.domain.BranchEventsService
import booking.modules.booking.domain.CalendarService
import booking.modules.booking.domain.MailDeliveryService
import booking.modules.booking.domain.ReassignService
import booking.modules.booking.domain.ScheduleService
import booking.modules.booking.domain.StaffAccessService
import booking.modules.booking.inbound.events.BookingListener
import booking.modules.booking.inbound.http.BranchPolicies
import booking.modules.booking.outbound.events.BookingEventPublisher
import booking.modules.booking.outbound.events.BranchNotificationSource
import booking.modules.booking.outbound.mail.SendGridClient
import booking.modules.booking.outbound.persistence.BranchLock

/** Builds the booking module over the platform; every member is built on first read. */
class BookingWiring(private val platform: PlatformWiring) {
    private val db get() = platform.db
    private val clock get() = platform.clock

    /** Seeds the authorizer catalogue and checks every operation has a row. */
    val authorizerBoot by lazy { AuthorizerBoot(db) }

    /** The LISTEN connection that turns branch notifications into events. */
    val branchNotifications by lazy { BranchNotificationSource(db.cfg) }

    /** The exclusive branch lock every schedule and booking write takes. */
    val lock by lazy { BranchLock(db) }

    /** Writes the outbox rows inside the booking's transaction. */
    val publisher by lazy { BookingEventPublisher() }

    /** Moves bookings when a schedule change displaces them. */
    val reassign by lazy { ReassignService(clock, publisher) }

    /** Confirms bookings. */
    val confirm by lazy { BookingConfirmService(lock, clock, publisher) }

    /** Cancels, finishes and reschedules bookings. */
    val changes by lazy { BookingChangeService(db, lock, clock, publisher) }

    /** Opening hours, closures and shifts. */
    val schedule by lazy { ScheduleService(db, lock, reassign) }

    /** Advisor skills and the active switch. */
    val advisors by lazy { AdvisorService(db, lock, reassign) }

    /** Branches and free times for the picker. */
    val availability by lazy { AvailabilityService(db, clock) }

    /** The staff assignment checks. */
    val access by lazy { StaffAccessService(db, clock) }

    /** The staff calendar. */
    val calendar by lazy { CalendarService(db, clock) }

    /** Live branch events for the staff stream. */
    val branchEvents by lazy { BranchEventsService(branchNotifications) }

    /** The branch-level policies the staff routes share. */
    val policies by lazy { BranchPolicies(access, platform.engine) }

    /** The mail provider. */
    val sendGrid by lazy {
        SendGridClient(platform.config.sendgrid.url, platform.config.sendgrid.apiKey, platform.config.mail.from)
    }

    /** Sends the queued mail. */
    val mailDelivery by lazy { MailDeliveryService(db, sendGrid) }

    /** The outbox worker loop. */
    val listener by lazy { BookingListener(mailDelivery) }
}
