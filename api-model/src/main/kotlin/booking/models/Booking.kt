package booking.models

import kotlinx.serialization.Serializable

/** A booking as the API shows it. Times are UTC instants. */
@Serializable
class Booking(
    val id: BookingId,
    val branchId: BranchId,
    val advisorId: AdvisorId,
    val typeId: AppointmentTypeId,
    val start: String,
    val end: String,
    val localDate: String,
    val status: String,
    val version: Int,
)
