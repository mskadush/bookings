package booking.modules.booking.inbound.http.models

import booking.models.AppointmentTypeId
import booking.models.BranchId
import kotlinx.serialization.Serializable

/** What the customer asks for: the advisor is chosen by the server. */
@Serializable
class ConfirmRequest(val branchId: BranchId, val typeId: AppointmentTypeId, val start: String)
