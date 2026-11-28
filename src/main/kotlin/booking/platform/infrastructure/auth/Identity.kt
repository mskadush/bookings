package booking.platform.infrastructure.auth

import za.skadush.framework.context.RequestContext

/** Principal kinds of the two token providers. */
const val CUSTOMER = "customer"
const val STAFF = "staff"

// Tier 1 is single-tenant: one org id for the whole service, as the library's RequestContext requires one.
const val ORG_ID = "bank"

/** The audit label of non-interactive work (the reassign sweep). */
const val SYSTEM_WHO = "system"

// TODO: MS - Does correlation id exist in RequestContext and if so, is its name configurable?
/** The audit label of whoever stands behind this context: `customer:<sub>`, `staff:<sub>` or `system`. */
// TODO: MS - Where does isSystemCaller come from?
fun RequestContext.who(): String = if (isSystemCaller()) SYSTEM_WHO else "${caller.kind}:${caller.id}"
