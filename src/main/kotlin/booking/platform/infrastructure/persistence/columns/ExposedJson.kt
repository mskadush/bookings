package booking.platform.infrastructure.persistence.columns

import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Table
import org.postgresql.util.PGobject

// Replaced by org.jetbrains.exposed:exposed-json (jsonb). Delete this file when that module is added.

/** A `jsonb` column as its JSON text. */
fun Table.jsonb(name: String): Column<String> = registerColumn(
    name,
    PgType<String>("JSONB", { (it as? PGobject)?.value ?: it.toString() }, { json ->
        PGobject().apply {
            type = "jsonb"
            value = json
        }
    }),
)
