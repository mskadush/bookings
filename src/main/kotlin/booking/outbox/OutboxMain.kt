package booking.outbox

import booking.DbConfig
import booking.connect

/** Outbox worker entry point. The send loop is plan item W10. */
fun main() {
    connect(DbConfig.fromEnv())
    TODO("W10: claim unsent rows and send them")
}
