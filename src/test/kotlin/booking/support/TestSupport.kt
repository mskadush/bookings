package booking.support

import booking.CompositionRoot
import booking.WiringOverrides

import booking.models.AdvisorId
import booking.models.AppointmentTypeId
import booking.models.BookingId
import booking.models.BranchId
import booking.models.CustomerId
import booking.models.EntityId
import booking.models.ShiftId
import booking.models.SkillId
import booking.models.Booking
import booking.modules.booking.domain.models.ConfirmRequest
import kotlinx.coroutines.runBlocking
import booking.platform.infrastructure.auth.CUSTOMER
import booking.platform.infrastructure.auth.ORG_ID
import booking.platform.infrastructure.auth.STAFF
import za.skadush.framework.context.OriginAdapter
import za.skadush.framework.context.Principal
import za.skadush.framework.context.RequestContext
import booking.modules.booking.outbound.persistence.booking
import booking.modules.booking.outbound.persistence.type
import booking.platform.infrastructure.auth.AuthSetup
import booking.platform.infrastructure.config.AppConfig
import booking.platform.infrastructure.config.DbConfig
import booking.platform.infrastructure.config.IssuerConfig
import booking.platform.infrastructure.config.MailFromConfig
import booking.platform.infrastructure.config.SendGridConfig
import booking.platform.infrastructure.config.TokenConfig
import booking.platform.infrastructure.persistence.Db
import booking.platform.infrastructure.persistence.columns.tstzrange
import booking.platform.infrastructure.persistence.connect
import booking.platform.infrastructure.persistence.migrate
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

val NOW: Instant = Instant.parse("2030-01-01T00:00:00Z")
val CLOCK: Clock = Clock.fixed(NOW, ZoneOffset.UTC)

/** A Tuesday inside the booking window, after the lead time. */
val TUESDAY: LocalDate = LocalDate.of(2030, 1, 8)

/** One schema per call in the Postgres Stove started, migrated and dropped at JVM exit. */
object TestDb {
    private val open = java.util.concurrent.ConcurrentLinkedQueue<Db>()

    /** Closes every pool made since the last call; each suite calls it when it ends. */
    fun closeAll() {
        generateSequence { open.poll() }.forEach { it.close() }
    }

    /** A pool the caller closes itself, such as the one under the Stove app. [closeAll] leaves it alone. */
    fun createOwned(): Db = create(track = false)

    fun create(track: Boolean = true): Db {
        val base = StoveEnv.jdbcBase
        val schema = "t_" + UUID.randomUUID().toString().replace("-", "")
        admin(base, "CREATE EXTENSION IF NOT EXISTS btree_gist SCHEMA public", "CREATE SCHEMA $schema")
        Runtime.getRuntime().addShutdownHook(Thread { runCatching { admin(base, "DROP SCHEMA $schema CASCADE") } })
        val sep = if ('?' in base) '&' else '?'
        val db = connect(DbConfig("$base${sep}currentSchema=$schema,public", "", "", 12, 3000))
        db.migrate()
        if (track) open.add(db)
        return db
    }

    private fun admin(url: String, vararg sql: String) {
        DriverManager.getConnection(url).use { c -> sql.forEach { s -> c.createStatement().use { it.execute(s) } } }
    }
}

// Test-only raw JDBC: tests arrange and inspect rows without the production code under test.
private fun bound(a: Any): Any = when (a) {
    is Instant -> a.atOffset(ZoneOffset.UTC)
    is EntityId -> a.value
    else -> a
}

private fun PreparedStatement.bind(args: Array<out Any>) {
    args.forEachIndexed { i, a -> setObject(i + 1, bound(a)) }
}

/** Runs a query and maps every row. */
fun <T> Connection.query(sql: String, vararg args: Any, map: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { ps ->
        ps.bind(args)
        ps.executeQuery().use { rs -> buildList { while (rs.next()) add(map(rs)) } }
    }

/** Runs an INSERT, UPDATE or DELETE and returns the row count. */
fun Connection.update(sql: String, vararg args: Any): Int =
    prepareStatement(sql).use { ps ->
        ps.bind(args)
        ps.executeUpdate()
    }

/** One pooled connection in autocommit mode. */
fun <T> Db.read(block: (Connection) -> T): T = ds.connection.use(block)

fun Db.insert(sql: String, vararg args: Any): UUID =
    read { c -> c.query(sql, *args) { it.getObject(1, UUID::class.java) }.single() }

fun Db.count(sql: String, vararg args: Any): Int = read { c -> c.query(sql, *args) { it.getInt(1) }.single() }

fun Db.exec(sql: String, vararg args: Any): Int = read { c -> c.update(sql, *args) }

/** One bank, branch, skill, 30 and 60 minute types, opening spans 09:00-17:00 local for two months, one advisor. */
class Fixture(val db: Db, zone: String = "Europe/London") {
    val zone: ZoneId = ZoneId.of(zone)
    val bankId = db.insert("INSERT INTO bank (name) VALUES ('Test') RETURNING id")
    val branchId = BranchId(
        db.insert("INSERT INTO branch (bank_id, name, time_zone) VALUES (?, 'B', ?) RETURNING id", bankId, zone),
    )
    val skillId = SkillId(db.insert("INSERT INTO skill (name) VALUES (?) RETURNING id", "skill-" + UUID.randomUUID()))
    val typeId = type(30)
    val type60Id = type(60)
    val advisorId: AdvisorId

    init {
        db.exec(
            """INSERT INTO opening_hours (branch_id, period)
               SELECT b.id, tstzrange((d + time '09:00') AT TIME ZONE b.time_zone,
                                      (d + time '17:00') AT TIME ZONE b.time_zone, '[)')
               FROM branch b, generate_series(timestamp '2029-12-31', timestamp '2030-02-28', interval '1 day') d
               WHERE b.id = ?""",
            branchId,
        )
        advisorId = advisor()
    }

    private fun type(minutes: Int) = AppointmentTypeId(
        db.insert(
            "INSERT INTO appointment_type (name, duration_minutes, skill_id) VALUES ('t', ?, ?) RETURNING id",
            minutes, skillId,
        ),
    )

    fun at(day: LocalDate, hour: Int, minute: Int = 0): Instant = day.atTime(hour, minute).atZone(zone).toInstant()

    /** A staff context holding the manager permission set at this branch today, with the catalogue seeded. */
    fun staffHere(subject: String = "s"): RequestContext {
        testRoot(db).booking.authorizerBoot.boot() // a TestDb schema has no permission grants until booted
        db.exec(
            "INSERT INTO staff_assignment (staff_subject, branch_id, valid_from, valid_to, permission_set) " +
                "VALUES (?, ?, '2000-01-01'::date, '2100-01-01'::date, 'manager')",
            subject, branchId,
        )
        return staff(subject)
    }

    /** A new advisor with the skill and a 09:00-17:00 shift on [TUESDAY]. */
    fun advisor(): AdvisorId {
        Thread.sleep(2) // advisors are tried in id order, and a UUIDv7 only orders across milliseconds
        val id = AdvisorId(
            db.insert(
                "INSERT INTO advisor (branch_id, staff_subject) VALUES (?, ?) RETURNING id",
                branchId, "s-" + UUID.randomUUID(),
            ),
        )
        db.exec("INSERT INTO advisor_skill (advisor_id, skill_id) VALUES (?, ?)", id, skillId)
        shift(id, at(TUESDAY, 9), at(TUESDAY, 17), "SHIFT")
        return id
    }

    fun shift(advisor: AdvisorId, from: Instant, to: Instant, kind: String): ShiftId = ShiftId(db.insert(
        "INSERT INTO advisor_shift (advisor_id, period, kind) VALUES (?, tstzrange(?, ?, '[)'), ?) RETURNING id",
        advisor, from, to, kind,
    ))

    /** Replaces the opening spans of the local [day] with [spans]; a gap between two of them is a closure. */
    fun openSpans(day: LocalDate, vararg spans: Pair<Instant, Instant>) {
        db.exec(
            "DELETE FROM opening_hours WHERE branch_id = ? AND period && tstzrange(?, ?, '[)')",
            branchId, at(day, 0), at(day.plusDays(1), 0),
        )
        for ((from, to) in spans) {
            val sql = "INSERT INTO opening_hours (branch_id, period) VALUES (?, tstzrange(?, ?, '[)'))"
            db.exec(sql, branchId, from, to)
        }
    }

    /** Opens 09:00-12:00 and 13:00-17:00 on [day]: closed for lunch. */
    fun lunchGap(day: LocalDate) = openSpans(day, at(day, 9) to at(day, 12), at(day, 13) to at(day, 17))

    /** The `from` and `to` query of one local day of this branch, as the clients send it. */
    fun window(day: LocalDate) = "from=${at(day, 0)}&to=${at(day.plusDays(1), 0)}"

    fun customer(): CustomerId = CustomerId(
        db.insert(
            "INSERT INTO customer (external_subject, email) VALUES (?, 'c@example.com') RETURNING id",
            "c-" + UUID.randomUUID(),
        ),
    )

    /** Inserts a booking row directly, so constraint tests skip the confirm checks. */
    fun book(
        customer: CustomerId,
        advisor: AdvisorId,
        from: Instant,
        to: Instant,
        status: String = "CONFIRMED",
        day: LocalDate = TUESDAY,
    ): BookingId = BookingId(db.insert(
        """INSERT INTO booking (customer_id, advisor_id, branch_id, type_id, period, local_date, status)
           VALUES (?, ?, ?, ?, tstzrange(?, ?, '[)'), ?, ?) RETURNING id""",
        customer, advisor, branchId, typeId, from, to, day, status,
    ))
}

/** A customer for the service entry points: the subject and email of the token, and the context built from it. */
class TestCaller(val subject: String, val email: String) {
    val ctx = RequestContext(
        userId = subject,
        orgId = ORG_ID,
        requestId = UUID.randomUUID().toString(),
        originAdapter = OriginAdapter.REST,
        caller = Principal(subject, CUSTOMER),
    )
}

fun caller(n: Int = 0) = TestCaller("sub-$n-${UUID.randomUUID()}", "c$n@example.com")

/** A staff member's context, as the routes build it once the branch checks passed. */
fun staff(subject: String = "s") = RequestContext(
    userId = subject,
    orgId = ORG_ID,
    requestId = UUID.randomUUID().toString(),
    originAdapter = OriginAdapter.REST,
    roles = setOf("staff"),
    caller = Principal(subject, STAFF),
)

/** A config for roots built over a test pool; the mail provider is [sendgridUrl], the issuers are never contacted. */
fun testConfig(db: Db, sendgridUrl: String = "http://127.0.0.1:1") = AppConfig(
    port = 0,
    db = db.cfg,
    token = TokenConfig("booking"),
    customer = IssuerConfig("customer", "http://127.0.0.1:1/customer"),
    staff = IssuerConfig("staff", "http://127.0.0.1:1/staff"),
    sendgrid = SendGridConfig(sendgridUrl, "test-key"),
    mail = MailFromConfig("bank@example.com"),
)

/** The app's wiring over the test pool, a fixed clock and the given token providers. */
fun testRoot(
    db: Db,
    clock: Clock = CLOCK,
    customerAuth: AuthSetup? = null,
    staffAuth: AuthSetup? = null,
    sendgridUrl: String = "http://127.0.0.1:1",
) = CompositionRoot(
    testConfig(db, sendgridUrl),
    WiringOverrides(db = { db }, clock = clock, customerAuth = customerAuth, staffAuth = staffAuth),
)

fun Db.confirm(clock: Clock, who: TestCaller, req: ConfirmRequest): Booking =
    runBlocking { testRoot(this@confirm, clock).booking.confirm.confirm(who.ctx, who.email, req) }

fun Db.cancel(ctx: RequestContext, id: BookingId, version: Int): Booking =
    runBlocking {
        val changes = testRoot(this@cancel).booking.changes
        if (ctx.caller.kind == STAFF) changes.staffCancel(ctx, id, version) else changes.cancel(ctx, id, version)
    }

fun Db.finish(ctx: RequestContext, clock: Clock, id: BookingId, version: Int, status: String): Booking =
    runBlocking { testRoot(this@finish, clock).booking.changes.finish(ctx, id, version, status) }

fun Db.reschedule(ctx: RequestContext, clock: Clock, id: BookingId, version: Int, start: Instant): Booking =
    runBlocking { testRoot(this@reschedule, clock).booking.changes.reschedule(ctx, id, version, start) }
