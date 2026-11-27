package booking

import booking.models.AdvisorId
import booking.modules.booking.domain.freeStarts
import booking.modules.booking.domain.models.AdvisorDay
import booking.modules.booking.domain.models.DayData
import booking.modules.booking.domain.models.Hours
import booking.modules.booking.domain.models.Rules
import booking.modules.booking.domain.models.Span
import booking.modules.booking.domain.nearest
import booking.modules.booking.domain.openSpan
import booking.modules.booking.domain.rejection
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val LONDON = ZoneId.of("Europe/London")
private val ONE = AdvisorId(UUID.randomUUID())
private val TWO = AdvisorId(UUID.randomUUID())
private val WINTER = LocalDate.of(2030, 1, 8)
private val EARLY: Instant = Instant.parse("2030-01-01T00:00:00Z")
private val HALF_HOUR = Duration.ofMinutes(30)
private val HOUR = Duration.ofHours(1)

private fun t(h: Int, m: Int = 0): Instant = WINTER.atTime(h, m).atZone(LONDON).toInstant()

private fun span(from: Instant, to: Instant) = Span(from, to)

private fun advisor(
    id: AdvisorId = ONE,
    shift: Span = span(t(9), t(17)),
    leave: List<Span> = emptyList(),
    booked: List<Span> = emptyList(),
) = AdvisorDay(id, listOf(shift), leave, booked)

private fun day(
    vararg advisors: AdvisorDay,
    closures: List<Span> = emptyList(),
    rules: Rules = Rules(30, HOUR),
    zone: ZoneId = LONDON,
    date: LocalDate = WINTER,
    hours: Hours = Hours(LocalTime.of(9, 0), LocalTime.of(17, 0)),
) = DayData(zone, date, rules, hours, closures, advisors.toList())

class FreeTimesTest {
    @Test
    fun `an empty day has a start every 30 minutes until the duration still fits`() {
        val d = day(advisor())
        assertEquals(16, d.freeStarts(HALF_HOUR, EARLY).size)
        assertEquals(t(16, 30), d.freeStarts(HALF_HOUR, EARLY).last())
        assertEquals(15, d.freeStarts(HOUR, EARLY).size)
        assertEquals(t(16), d.freeStarts(HOUR, EARLY).last())
    }

    @Test
    fun `ranges are half open`() {
        val d = day(advisor(booked = listOf(span(t(10), t(11)))))
        val half = d.freeStarts(HALF_HOUR, EARLY)
        assertTrue(t(9, 30) in half && t(11) in half)
        assertFalse(t(10) in half || t(10, 30) in half)
        val hour = d.freeStarts(HOUR, EARLY)
        assertTrue(t(9) in hour && t(11) in hour)
        assertFalse(t(9, 30) in hour || t(10, 30) in hour)
    }

    @Test
    fun `a start is free if any advisor is free`() {
        val busy = advisor(ONE, booked = listOf(span(t(10), t(11))))
        assertTrue(t(10) in day(busy, advisor(TWO)).freeStarts(HOUR, EARLY))
        assertFalse(t(10) in day(busy, advisor(TWO, booked = listOf(span(t(10), t(10, 30))))).freeStarts(HOUR, EARLY))
    }

    @Test
    fun `leave and shift edges limit the start`() {
        val d = day(advisor(shift = span(t(9), t(13)), leave = listOf(span(t(10), t(11)))))
        assertEquals(listOf(t(9), t(9, 30), t(11), t(11, 30), t(12), t(12, 30)), d.freeStarts(HALF_HOUR, EARLY))
    }

    @Test
    fun `a closure removes overlapping starts for every advisor`() {
        val d = day(advisor(ONE), advisor(TWO), closures = listOf(span(t(12), t(13))))
        val starts = d.freeStarts(HOUR, EARLY)
        assertFalse(t(11, 30) in starts || t(12) in starts || t(12, 30) in starts)
        assertTrue(t(11) in starts && t(13) in starts)
    }

    @Test
    fun `lead time and booking window cut the ends`() {
        val d = day(advisor(), rules = Rules(1, HOUR))
        assertEquals(t(10), d.freeStarts(HALF_HOUR, t(9)).first())
        assertTrue(d.freeStarts(HALF_HOUR, t(9).minus(Duration.ofDays(2))).isEmpty())
        assertEquals("too_far", d.rejection(span(t(10), t(11)), t(9).minus(Duration.ofDays(2))))
    }

    @Test
    fun `rejection names the first broken rule`() {
        val d = day(advisor(), closures = listOf(span(t(12), t(13))))
        assertEquals("too_soon", d.rejection(span(t(10), t(11)), t(9, 30)))
        assertEquals("outside_hours", d.rejection(span(t(8), t(9)), EARLY))
        assertEquals("outside_hours", d.rejection(span(t(16, 30), t(17, 30)), EARLY))
        assertEquals("not_on_grid", d.rejection(span(t(10, 15), t(10, 45)), EARLY))
        assertEquals("closed", d.rejection(span(t(12), t(12, 30)), EARLY))
        assertEquals(null, d.rejection(span(t(11), t(12)), EARLY))
    }

    @Test
    fun `spring forward day has one hour less`() {
        val date = LocalDate.of(2030, 3, 31)
        val hours = Hours(LocalTime.MIDNIGHT, LocalTime.of(4, 0))
        val open = day(date = date, hours = hours).openSpan()!!
        val d = day(advisor(shift = open), date = date, hours = hours, rules = Rules(60, Duration.ZERO))
        val expected = listOf("00:00", "00:30", "01:00", "01:30", "02:00", "02:30")
            .map { Instant.parse("2030-03-31T${it}:00Z") }
        assertEquals(expected, d.freeStarts(HALF_HOUR, Instant.parse("2030-03-01T00:00:00Z")))
    }

    @Test
    fun `fall back day has one hour more`() {
        val date = LocalDate.of(2030, 10, 27)
        val hours = Hours(LocalTime.MIDNIGHT, LocalTime.of(4, 0))
        val open = day(date = date, hours = hours).openSpan()!!
        val d = day(advisor(shift = open), date = date, hours = hours, rules = Rules(60, Duration.ZERO))
        val starts = d.freeStarts(HALF_HOUR, Instant.parse("2030-10-01T00:00:00Z"))
        assertEquals(10, starts.size)
        assertEquals(Instant.parse("2030-10-26T23:00:00Z"), starts.first())
        assertEquals(Instant.parse("2030-10-27T03:30:00Z"), starts.last())
    }

    @Test
    fun `nearest returns the closest times in order`() {
        val times = listOf(t(9), t(10), t(11), t(14), t(16))
        assertEquals(listOf(t(10), t(11), t(14)), times.nearest(t(12), 3))
    }
}
