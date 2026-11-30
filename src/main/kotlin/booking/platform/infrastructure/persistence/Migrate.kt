package booking.platform.infrastructure.persistence

import org.flywaydb.core.Flyway

/** Applies the `V<timestamp>__name.sql` files; Flyway's own lock makes concurrent API starts wait. */
fun Db.migrate() {
    Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate()
}
