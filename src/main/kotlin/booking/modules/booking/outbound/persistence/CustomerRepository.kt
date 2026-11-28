package booking.modules.booking.outbound.persistence

import booking.models.CustomerId
import booking.modules.booking.outbound.persistence.models.Customers
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select

/** The customer row, created on first sight, then locked: one confirm per customer at a time. */
internal fun BranchTx.lockCustomer(subject: String, email: String): CustomerId {
    // TODO: MS - What does lockCustomer do? what is insertIgnore?
    Customers.insertIgnore {
        it[externalSubject] = subject
        it[Customers.email] = email
    }
    return Customers.select(Customers.id).where { Customers.externalSubject eq subject }
        .forUpdate(ForUpdateOption.ForUpdate).single()[Customers.id].let { CustomerId(it) }
}
