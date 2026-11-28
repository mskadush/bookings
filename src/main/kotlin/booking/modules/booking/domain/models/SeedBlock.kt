package booking.modules.booking.domain.models

import booking.platform.infrastructure.ktor.requireValidDomain
import kotlinx.serialization.Serializable
import za.skadush.framework.validation.NotBlank

/** A permission the seed defines, with the error code a denial carries. */
@Serializable
class SeedPermission(@NotBlank val id: String, @NotBlank val errorCode: String, @NotBlank val description: String) {
    init {
        requireValidDomain(serializer(), this)
    }
}

/** The permissions a permission set holds. */
@Serializable
class SeedGrant(@NotBlank val permissionSet: String, val permissions: List<String>) {
    init {
        requireValidDomain(serializer(), this)
    }
}

/** An operation the seed catalogues; [permission] is what it needs, null for none. */
@Serializable
class SeedOperation(@NotBlank val id: String, val permission: String? = null) {
    init {
        requireValidDomain(serializer(), this)
    }
}

/** A seed block: its id is recorded once it has run, so its content is never edited afterwards. */
@Serializable
class SeedBlock(
    @NotBlank val id: String,
    val permissions: List<SeedPermission>,
    val grants: List<SeedGrant>,
    val operations: List<SeedOperation>,
) {
    init {
        requireValidDomain(serializer(), this)
    }
}

/** `authz-seed.conf`: the blocks in the order they run. */
@Serializable
class SeedFile(val blocks: List<SeedBlock>) {
    init {
        requireValidDomain(serializer(), this)
    }
}
