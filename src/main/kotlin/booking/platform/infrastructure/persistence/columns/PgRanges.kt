package booking.platform.infrastructure.persistence.columns

import booking.modules.booking.domain.models.Span
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.QueryBuilder
import org.jetbrains.exposed.v1.core.QueryParameter
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.append
import org.postgresql.util.PGobject
import java.time.Instant
import java.time.OffsetDateTime

// No Exposed module covers tstzrange or the && operator; these stay hand-written.

private val OFFSET_HOURS_ONLY = Regex("[+-]\\d{2}$")

internal fun parseInstant(text: String): Instant {
    val iso = text.trim('"').replace(' ', 'T').let { if (OFFSET_HOURS_ONLY.containsMatchIn(it)) "$it:00" else it }
    return OffsetDateTime.parse(iso).toInstant()
}

private fun rangeText(span: Span) = "[${span.start},${span.end})"

// Postgres prints a range as ["2030-01-08 09:00:00+00","2030-01-08 17:00:00+00").
private fun rangeFromDb(value: Any): Span {
    val text = (value as? PGobject)?.value ?: value.toString()
    val (lo, hi) = text.substring(1, text.length - 1).split(',')
    return Span(parseInstant(lo), parseInstant(hi))
}

private fun rangeObject(span: Span) = PGobject().apply {
    type = "tstzrange"
    value = rangeText(span)
}

/** A `tstzrange` column read and written as a half-open [Span]. */
fun Table.tstzrange(name: String): Column<Span> = registerColumn(
    name,
    PgType<Span>("TSTZRANGE", ::rangeFromDb, ::rangeObject, { "'${rangeText(it)}'::tstzrange" }),
)

/** `a && b` on two range expressions. */
private class Overlaps(private val left: Expression<*>, private val right: Expression<*>) : Op<Boolean>() {
    override fun toQueryBuilder(queryBuilder: QueryBuilder) {
        queryBuilder { append(left, " && ", right) }
    }
}

/** True when this range column overlaps [span]. */
infix fun Column<Span>.overlaps(span: Span): Op<Boolean> =
    Overlaps(this, QueryParameter(span, columnType))
