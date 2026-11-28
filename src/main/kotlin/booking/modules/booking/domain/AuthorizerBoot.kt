package booking.modules.booking.domain

import booking.models.PermissionSet
import booking.modules.booking.domain.models.Operations
import booking.modules.booking.domain.models.SeedBlock
import booking.modules.booking.domain.models.SeedFile
import booking.modules.booking.outbound.persistence.ReadTx
import booking.modules.booking.outbound.persistence.applyOnce
import booking.modules.booking.outbound.persistence.catalogueOperationIds
import booking.modules.booking.outbound.persistence.defineOperation
import booking.modules.booking.outbound.persistence.definePermission
import booking.modules.booking.outbound.persistence.grant
import booking.modules.booking.outbound.persistence.inTx
import booking.platform.infrastructure.persistence.Db
import io.ktor.http.HttpStatusCode
import za.skadush.framework.models.ModulithException

private fun ReadTx.applyBlock(block: SeedBlock) {
    for (p in block.permissions) definePermission(p.id, p.errorCode, p.description)
    for (g in block.grants) for (p in g.permissions) grant(PermissionSet(g.permissionSet), p)
    for (op in block.operations) defineOperation(op.id, op.permission, op.id)
}

private fun uncatalogued(missing: List<String>) = ModulithException(
    displayMessage = "Server configuration error.",
    message = "Declared operations have no catalogue row",
    statusCode = HttpStatusCode.InternalServerError,
    errorCode = "operations_not_catalogued",
    metadata = mapOf("operations" to missing.joinToString(",")),
)

/** Seeds the authorizer catalogue once from `authz-seed.conf`, then refuses to boot if an operation has no row. */
class AuthorizerBoot(private val db: Db, private val seeds: SeedFile) {
    /** Runs every seed block not yet in the ledger, then checks the catalogue covers [Operations.all]. */
    fun boot() {
        db.inTx {
            for (block in seeds.blocks) applyOnce(block.id) { applyBlock(block) }
            val missing = Operations.all.map { it.id } - catalogueOperationIds()
            if (missing.isNotEmpty()) throw uncatalogued(missing)
        }
    }
}
