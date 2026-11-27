@file:UseSerializers(UuidSerializer::class)

package booking.models

import booking.UuidSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.util.UUID

/** An entity id. Each entity has its own type so a branch id never passes for an advisor id. */
interface EntityId {
    /** The raw uuid, for the database and the wire. */
    val value: UUID
}

/** A branch. */
@Serializable
@JvmInline
value class BranchId(override val value: UUID) : EntityId {
    override fun toString() = value.toString()
}

/** An advisor. */
@Serializable
@JvmInline
value class AdvisorId(override val value: UUID) : EntityId {
    override fun toString() = value.toString()
}

/** A booking. */
@Serializable
@JvmInline
value class BookingId(override val value: UUID) : EntityId {
    override fun toString() = value.toString()
}

/** A branch closure. */
@Serializable
@JvmInline
value class ClosureId(override val value: UUID) : EntityId {
    override fun toString() = value.toString()
}

/** A shift or leave of an advisor. */
@Serializable
@JvmInline
value class ShiftId(override val value: UUID) : EntityId {
    override fun toString() = value.toString()
}

/** A skill an advisor can hold. */
@Serializable
@JvmInline
value class SkillId(override val value: UUID) : EntityId {
    override fun toString() = value.toString()
}

/** A bookable appointment type. */
@Serializable
@JvmInline
value class AppointmentTypeId(override val value: UUID) : EntityId {
    override fun toString() = value.toString()
}

/** A customer. */
@Serializable
@JvmInline
value class CustomerId(override val value: UUID) : EntityId {
    override fun toString() = value.toString()
}
