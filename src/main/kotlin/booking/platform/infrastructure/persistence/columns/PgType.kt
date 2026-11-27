package booking.platform.infrastructure.persistence.columns

import org.jetbrains.exposed.v1.core.ColumnType

// Generic Exposed column type configured by lambdas; shared by the hand-written Postgres column types.

internal class PgType<T : Any>(
    private val sql: String,
    private val read: (Any) -> T,
    private val write: (T) -> Any = { it },
    private val literal: (T) -> String = { "'$it'" },
) : ColumnType<T>() {
    override fun sqlType() = sql

    override fun valueFromDB(value: Any): T = read(value)

    override fun notNullValueToDB(value: T): Any = write(value)

    override fun nonNullValueToString(value: T) = literal(value)
}
