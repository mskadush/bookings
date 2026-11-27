package booking.modules.booking.domain.models

/** Who changed a booking: the audit label, and for a customer the subject that must own it. */
class Actor(val label: String, val customerSubject: String? = null) {
    companion object {
        val SYSTEM = Actor("system")
    }
}
