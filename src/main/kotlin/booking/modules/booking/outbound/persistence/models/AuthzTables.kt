package booking.modules.booking.outbound.persistence.models

import org.jetbrains.exposed.v1.core.Table

object AuthzPermissions : Table("authz_permission") {
    val id = text("id")
    val errorCode = text("error_code")
    val description = text("description")
    override val primaryKey = PrimaryKey(id)
}

object AuthzOperations : Table("authz_operation") {
    val id = text("id")
    val permissionId = text("permission_id").nullable()
    val description = text("description")
    override val primaryKey = PrimaryKey(id)
}

object AuthzPermissionSetGrants : Table("authz_permission_set_grant") {
    val permissionSet = text("permission_set")
    val permissionId = text("permission_id")
    override val primaryKey = PrimaryKey(permissionSet, permissionId)
}

object AuthzSeedLedger : Table("authz_seed_ledger") {
    val migrationId = text("migration_id")
    override val primaryKey = PrimaryKey(migrationId)
}
