package booking

import com.auth0.jwt.interfaces.Payload
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

internal const val CUSTOMER_TENANT = "tenant"
internal const val STAFF_TENANT = "bank"

/** The global bank directory: tenant (one per bank) to home region. IDs only, no personal data. */
class Directory(private val homes: Map<String, String>) {
    /** The region that holds this tenant's data, or null if the tenant is unknown. */
    fun regionOf(tenant: String?): String? = tenant?.let { homes[it] }

    companion object {
        private val SHAPE = MapSerializer(String.serializer(), String.serializer())

        fun parse(json: String) = Directory(Json.decodeFromString(SHAPE, json))

        fun fromFile(path: String) = parse(File(path).readText())
    }
}

/** Defence behind the edge: a token whose tenant is homed elsewhere authenticates nowhere in this region. */
class TenantGuard(val region: String, private val directory: Directory) {
    /** True when the token's [claim] names a tenant homed in this region. */
    fun accepts(payload: Payload, claim: String): Boolean =
        directory.regionOf(payload.getClaim(claim).asString()) == region
}
