package booking.modules.booking.outbound.persistence

import booking.models.CustomerId
import booking.modules.booking.outbound.persistence.models.Customers
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select

/**
 * The customer row, created on first sight, then locked: one confirm per customer at a time.
 *
 * `insertIgnore` is `INSERT ... ON CONFLICT DO NOTHING`: a first-time customer gets a row, a known one is left as it
 * is, and two first-time confirms cannot both fail on the unique subject. The `FOR UPDATE` read then makes a second
 * confirm of the same customer wait, so the one-booking-per-day check cannot be raced.
 */
fun BranchTx.lockCustomer(subject: String, email: String): CustomerId {
    Customers.insertIgnore {
        it[externalSubject] = subject
        it[Customers.email] = email
    }
    return Customers.select(Customers.id).where { Customers.externalSubject eq subject }
        .forUpdate(ForUpdateOption.ForUpdate).single()[Customers.id].let { CustomerId(it) }
}
