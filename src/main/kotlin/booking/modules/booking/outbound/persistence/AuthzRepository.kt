package booking.modules.booking.outbound.persistence

import booking.models.PermissionSet
import booking.modules.booking.outbound.persistence.models.AuthzOperations
import booking.modules.booking.outbound.persistence.models.AuthzPermissionSetGrants
import booking.modules.booking.outbound.persistence.models.AuthzPermissions
import booking.modules.booking.outbound.persistence.models.AuthzSeedLedger
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll

/**
 * Runs [block] once per [migrationId] across every boot and every instance, in the transaction that records it.
 *
 * Blocks are append-only: a block that has run is never edited, a new capability is a new block.
 */
fun ReadTx.applyOnce(migrationId: String, block: ReadTx.() -> Unit): Boolean {
    val first = AuthzSeedLedger.insertIgnore { it[AuthzSeedLedger.migrationId] = migrationId }.insertedCount > 0
    if (first) block()
    return first
}

/** Defines a permission and the error code its refusal carries. */
fun ReadTx.definePermission(id: String, errorCode: String, description: String) {
    AuthzPermissions.insert {
        it[AuthzPermissions.id] = id
        it[AuthzPermissions.errorCode] = errorCode
        it[AuthzPermissions.description] = description
    }
}

/** Declares an operation in the catalogue; [permissionId] is null for an operation any caller of its kind may run. */
fun ReadTx.defineOperation(id: String, permissionId: String?, description: String) {
    AuthzOperations.insert {
        it[AuthzOperations.id] = id
        it[AuthzOperations.permissionId] = permissionId
        it[AuthzOperations.description] = description
    }
}

/** Gives every holder of [permissionSet] the permission. */
fun ReadTx.grant(permissionSet: PermissionSet, permissionId: String) {
    AuthzPermissionSetGrants.insert {
        it[AuthzPermissionSetGrants.permissionSet] = permissionSet.name
        it[AuthzPermissionSetGrants.permissionId] = permissionId
    }
}

/** The ids of every operation that has a catalogue row. */
fun ReadTx.catalogueOperationIds(): Set<String> = AuthzOperations.selectAll().map { it[AuthzOperations.id] }.toSet()

/** The permission ids held by any of [permissionSets]. */
fun ReadTx.permissionsOf(permissionSets: Collection<PermissionSet>): Set<String> = AuthzPermissionSetGrants.selectAll()
    .where { AuthzPermissionSetGrants.permissionSet inList permissionSets.map { it.name } }
    .map { it[AuthzPermissionSetGrants.permissionId] }
    .toSet()
