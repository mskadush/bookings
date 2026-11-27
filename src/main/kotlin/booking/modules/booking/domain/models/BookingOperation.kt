package booking.modules.booking.domain.models

import za.skadush.framework.authz.Permission

/** One route of the API. [permission] is what a staff caller must hold on the branch; null needs none. */
class BookingOperation(val id: String, val permission: Permission?)
