package booking.models

import kotlinx.serialization.Serializable

/** A named set of permissions, such as `staff` or `manager`; what each one holds is catalogue data. */
@JvmInline
@Serializable
value class PermissionSet(val name: String)
