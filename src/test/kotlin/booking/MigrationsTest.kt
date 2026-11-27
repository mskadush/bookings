package booking

import booking.platform.infrastructure.persistence.migrate
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private const val EXCLUSION = "23P01"
private const val UNIQUE = "23505"

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MigrationsTest {
    private val db = TestDb.create()
    private val f = Fixture(db)
    private val nine = f.at(TUESDAY, 9)
    private val ten = f.at(TUESDAY, 10)
    private val eleven = f.at(TUESDAY, 11)
    private val twelve = f.at(TUESDAY, 12)

    // One row per migration file shipped in src/main/resources/db/migration.
    private fun migrationFiles(): Int {
        val dir = checkNotNull(javaClass.classLoader.getResource("db/migration")) { "no db/migration on the classpath" }
        return File(dir.toURI()).list().orEmpty().count { it.endsWith(".sql") }
    }

    private fun sqlState(block: () -> Unit) = assertFailsWith<SQLException> { block() }.sqlState

    @Test
    fun `seed and rerun are applied once`() {
        assertEquals(50, db.count("SELECT count(*) FROM branch WHERE name LIKE 'Branch %'"))
        db.migrate()
        assertEquals(migrationFiles(), db.count("SELECT count(*) FROM schema_migration"))
    }

    @Test
    fun `uuidv7 makes a version 7 RFC variant id from the current time`() {
        val id = db.read { c -> c.query("SELECT uuidv7()") { it.getObject(1, UUID::class.java) }.single() }
        assertEquals(7, id.version())
        assertEquals(2, id.variant())
        assertTrue(abs((id.mostSignificantBits ushr 16) - System.currentTimeMillis()) < 60_000)
    }

    @Test
    fun `overlapping bookings of one advisor are refused`() {
        val advisor = f.advisor()
        f.book(f.customer(), advisor, ten, eleven)
        assertEquals(EXCLUSION, sqlState { f.book(f.customer(), advisor, f.at(TUESDAY, 10, 30), twelve) })
    }

    @Test
    fun `touching ranges and other advisors do not overlap`() {
        val advisor = f.advisor()
        f.book(f.customer(), advisor, ten, eleven)
        f.book(f.customer(), advisor, eleven, f.at(TUESDAY, 11, 30))
        f.book(f.customer(), advisor, nine, ten)
        f.book(f.customer(), f.advisor(), ten, eleven)
    }

    @Test
    fun `a cancelled booking frees the time`() {
        val advisor = f.advisor()
        f.book(f.customer(), advisor, ten, eleven, status = "CANCELLED")
        f.book(f.customer(), advisor, ten, eleven)
        f.book(f.customer(), advisor, ten, eleven, status = "CANCELLED")
    }

    @Test
    fun `completed and no-show bookings keep the time`() {
        for (status in listOf("COMPLETED", "NO_SHOW")) {
            val advisor = f.advisor()
            f.book(f.customer(), advisor, ten, eleven, status = status)
            assertEquals(EXCLUSION, sqlState { f.book(f.customer(), advisor, ten, eleven) }, status)
        }
    }

    @Test
    fun `a customer has one live booking per day`() {
        val customer = f.customer()
        val first = f.book(customer, f.advisor(), ten, eleven)
        assertEquals(UNIQUE, sqlState { f.book(customer, f.advisor(), twelve, f.at(TUESDAY, 13)) })
        f.book(customer, f.advisor(), twelve, f.at(TUESDAY, 13), day = TUESDAY.plusDays(1))
        db.exec("UPDATE booking SET status = 'CANCELLED' WHERE id = ?", first)
        f.book(customer, f.advisor(), twelve, f.at(TUESDAY, 13))
    }

    @Test
    fun `completed and no-show bookings still use the customer's day`() {
        for (status in listOf("COMPLETED", "NO_SHOW")) {
            val customer = f.customer()
            f.book(customer, f.advisor(), ten, eleven, status = status)
            assertEquals(UNIQUE, sqlState { f.book(customer, f.advisor(), twelve, f.at(TUESDAY, 13)) }, status)
        }
    }

    @Test
    fun `outbox is unique per booking, event and version`() {
        val id = f.book(f.customer(), f.advisor(), ten, eleven)
        val sql = "INSERT INTO outbox (booking_id, event, version, payload) VALUES (?, ?, ?, '{}'::jsonb)"
        db.exec(sql, id, "CONFIRMED", 1)
        db.exec(sql, id, "CONFIRMED", 2)
        db.exec(sql, id, "CANCELLED", 1)
        assertEquals(UNIQUE, sqlState { db.exec(sql, id, "CONFIRMED", 1) })
    }

    @Test
    fun `ranges must be bounded and not empty`() {
        val same: Instant = ten
        assertEquals("23514", sqlState { f.closure(same, same) })
    }
}
