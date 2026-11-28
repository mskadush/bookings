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
import booking.modules.booking.domain.requireBookable
import booking.platform.infrastructure.config.AppConfig
import booking.platform.infrastructure.config.DbConfig
import booking.platform.infrastructure.config.IssuerConfig
import booking.support.*
import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.aroundEachTest
import de.infix.testBalloon.framework.core.testScope
import de.infix.testBalloon.framework.core.testSuite
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import za.skadush.framework.models.ModulithException

// The error code of the first rule the slot breaks, or null when it is bookable.
private fun DayData.rejection(slot: Span, now: Instant): String? =
    try {
        requireBookable(slot, now)
        null
    } catch (e: ModulithException) {
        e.errorCode
    }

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

private class FreeTimesCases {
    fun `an empty day has a start every 30 minutes until the duration still fits`() {
        val d = day(advisor())
        assertEquals(16, d.freeStarts(HALF_HOUR, EARLY).size)
        assertEquals(t(16, 30), d.freeStarts(HALF_HOUR, EARLY).last())
        assertEquals(15, d.freeStarts(HOUR, EARLY).size)
        assertEquals(t(16), d.freeStarts(HOUR, EARLY).last())
    }

    fun `ranges are half open`() {
        val d = day(advisor(booked = listOf(span(t(10), t(11)))))
        val half = d.freeStarts(HALF_HOUR, EARLY)
        assertTrue(t(9, 30) in half && t(11) in half)
        assertFalse(t(10) in half || t(10, 30) in half)
        val hour = d.freeStarts(HOUR, EARLY)
        assertTrue(t(9) in hour && t(11) in hour)
        assertFalse(t(9, 30) in hour || t(10, 30) in hour)
    }

    fun `a start is free if any advisor is free`() {
        val busy = advisor(ONE, booked = listOf(span(t(10), t(11))))
        assertTrue(t(10) in day(busy, advisor(TWO)).freeStarts(HOUR, EARLY))
        assertFalse(t(10) in day(busy, advisor(TWO, booked = listOf(span(t(10), t(10, 30))))).freeStarts(HOUR, EARLY))
    }

    fun `leave and shift edges limit the start`() {
        val d = day(advisor(shift = span(t(9), t(13)), leave = listOf(span(t(10), t(11)))))
        assertEquals(listOf(t(9), t(9, 30), t(11), t(11, 30), t(12), t(12, 30)), d.freeStarts(HALF_HOUR, EARLY))
    }

    fun `a closure removes overlapping starts for every advisor`() {
        val d = day(advisor(ONE), advisor(TWO), closures = listOf(span(t(12), t(13))))
        val starts = d.freeStarts(HOUR, EARLY)
        assertFalse(t(11, 30) in starts || t(12) in starts || t(12, 30) in starts)
        assertTrue(t(11) in starts && t(13) in starts)
    }

    fun `lead time and booking window cut the ends`() {
        val d = day(advisor(), rules = Rules(1, HOUR))
        assertEquals(t(10), d.freeStarts(HALF_HOUR, t(9)).first())
        assertTrue(d.freeStarts(HALF_HOUR, t(9).minus(Duration.ofDays(2))).isEmpty())
        assertEquals("too_far", d.rejection(span(t(10), t(11)), t(9).minus(Duration.ofDays(2))))
    }

    fun `rejection names the first broken rule`() {
        val d = day(advisor(), closures = listOf(span(t(12), t(13))))
        assertEquals("too_soon", d.rejection(span(t(10), t(11)), t(9, 30)))
        assertEquals("outside_hours", d.rejection(span(t(8), t(9)), EARLY))
        assertEquals("outside_hours", d.rejection(span(t(16, 30), t(17, 30)), EARLY))
        assertEquals("not_on_grid", d.rejection(span(t(10, 15), t(10, 45)), EARLY))
        assertEquals("closed", d.rejection(span(t(12), t(12, 30)), EARLY))
        assertEquals(null, d.rejection(span(t(11), t(12)), EARLY))
    }

    fun `spring forward day has one hour less`() {
        val date = LocalDate.of(2030, 3, 31)
        val hours = Hours(LocalTime.MIDNIGHT, LocalTime.of(4, 0))
        val open = day(date = date, hours = hours).openSpan()!!
        val d = day(advisor(shift = open), date = date, hours = hours, rules = Rules(60, Duration.ZERO))
        val expected = listOf("00:00", "00:30", "01:00", "01:30", "02:00", "02:30")
            .map { Instant.parse("2030-03-31T${it}:00Z") }
        assertEquals(expected, d.freeStarts(HALF_HOUR, Instant.parse("2030-03-01T00:00:00Z")))
    }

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

    fun `nearest returns the closest times in order`() {
        val times = listOf(t(9), t(10), t(11), t(14), t(16))
        assertEquals(listOf(t(10), t(11), t(14)), times.nearest(t(12), 3))
    }
}

private class ConfigCases {
    private val env = mapOf(
        "DB_URL" to "jdbc:postgresql://db/booking",
        "CUSTOMER_ISSUER" to "https://customers",
        "CUSTOMER_JWKS_URL" to "https://customers/jwks",
        "STAFF_ISSUER" to "https://staff",
        "STAFF_JWKS_URL" to "https://staff/jwks",
        "SENDGRID_API_KEY" to "key",
    )

    fun `the committed file decodes with only the required keys set`() {
        val cfg = AppConfig.load(env)
        assertEquals(8080, cfg.port)
        assertEquals(DbConfig("jdbc:postgresql://db/booking", "", "", 10), cfg.db)
        assertEquals("booking", cfg.token.audience)
        assertEquals(IssuerConfig("https://staff", "https://staff/jwks"), cfg.staff)
        assertEquals("bookings@example.com", cfg.mail.from)
    }

    fun `a missing key lists itself`() {
        val e = assertFailsWith<ModulithException> { AppConfig.load(env - "DB_URL" - "SENDGRID_API_KEY") }
        assertEquals("config_invalid", e.errorCode)
        assertTrue("db.url" in e.metadata && "sendgrid.api-key" in e.metadata, e.metadata.toString())
        assertTrue("DB_URL" in e.metadata.getValue("db.url"))
    }

    fun `an env name overrides the file`() {
        val cfg = AppConfig.load(env + mapOf("PORT" to "9090", "DB_POOL_SIZE" to "3", "TOKEN_AUDIENCE" to "bank"))
        assertEquals(9090, cfg.port)
        assertEquals(3, cfg.db.poolSize)
        assertEquals("bank", cfg.token.audience)
    }
}

val BookingUnitTest by testSuite("booking unit", testConfig = TestConfig.testScope(isEnabled = false)) {
    testSuite("free times", testConfig = suiteEnd()) {
        test("an empty day has a start every 30 minutes until the duration still fits") {
            FreeTimesCases().`an empty day has a start every 30 minutes until the duration still fits`()
        }
        test("ranges are half open") {
            FreeTimesCases().`ranges are half open`()
        }
        test("a start is free if any advisor is free") {
            FreeTimesCases().`a start is free if any advisor is free`()
        }
        test("leave and shift edges limit the start") {
            FreeTimesCases().`leave and shift edges limit the start`()
        }
        test("a closure removes overlapping starts for every advisor") {
            FreeTimesCases().`a closure removes overlapping starts for every advisor`()
        }
        test("lead time and booking window cut the ends") {
            FreeTimesCases().`lead time and booking window cut the ends`()
        }
        test("rejection names the first broken rule") {
            FreeTimesCases().`rejection names the first broken rule`()
        }
        test("spring forward day has one hour less") {
            FreeTimesCases().`spring forward day has one hour less`()
        }
        test("fall back day has one hour more") {
            FreeTimesCases().`fall back day has one hour more`()
        }
        test("nearest returns the closest times in order") {
            FreeTimesCases().`nearest returns the closest times in order`()
        }
    }

    testSuite("config", testConfig = suiteEnd()) {
        test("the committed file decodes with only the required keys set") {
            ConfigCases().`the committed file decodes with only the required keys set`()
        }
        test("a missing key lists itself") {
            ConfigCases().`a missing key lists itself`()
        }
        test("an env name overrides the file") {
            ConfigCases().`an env name overrides the file`()
        }
    }
}
