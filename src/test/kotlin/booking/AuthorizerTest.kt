package booking

import booking.modules.booking.domain.models.Operations
import booking.modules.booking.outbound.persistence.applyOnce
import booking.modules.booking.outbound.persistence.inTx
import io.ktor.http.HttpStatusCode
import za.skadush.framework.models.ModulithException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AuthorizerTest {
    private val db = TestDb.create()

    @Test
    fun `boot seeds the catalogue once and every declared operation has a row`() {
        testRoot(db).booking.authorizerBoot.boot()
        testRoot(db).booking.authorizerBoot.boot()
        assertEquals(Operations.all.size, db.count("SELECT count(*) FROM authz_operation"))
        assertEquals(1, db.count("SELECT count(*) FROM authz_seed_ledger"))
        assertEquals(2, db.count("SELECT count(*) FROM authz_role_grant WHERE role = 'staff'"))
        assertEquals(4, db.count("SELECT count(*) FROM authz_role_grant WHERE role = 'manager'"))
    }

    @Test
    fun `a declared operation without a catalogue row refuses boot`() {
        testRoot(db).booking.authorizerBoot.boot()
        db.exec("DELETE FROM authz_operation WHERE id = ?", Operations.StaffCalendarRead.id)
        val failure = assertFailsWith<ModulithException> { testRoot(db).booking.authorizerBoot.boot() }
        assertEquals(HttpStatusCode.InternalServerError, failure.statusCode)
        assertTrue(Operations.StaffCalendarRead.id in failure.metadata.getValue("operations"))
    }

    @Test
    fun `a block with the same id runs once`() {
        var runs = 0
        repeat(2) { db.inTx { applyOnce("test-block") { runs++ } } }
        assertEquals(1, runs)
    }
}
