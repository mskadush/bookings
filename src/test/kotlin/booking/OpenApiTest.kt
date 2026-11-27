package booking

import booking.platform.infrastructure.auth.AuthSetup
import booking.platform.infrastructure.ktor.module
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

private val ALGORITHM = Algorithm.HMAC256("test-secret")
private val auth: AuthSetup = { verifier(JWT.require(ALGORITHM).build()) }
private val METHODS = setOf("get", "post", "put", "delete", "patch")

// the 22 declared operations plus the health probe and this document
private const val DOCUMENTED_ROUTES = 24

class OpenApiTest {
    private val db = TestDb.create()

    @Test
    fun `every route is described under its own operationId`() = testApplication {
        application { module(testRoot(db, customerAuth = auth, staffAuth = auth)) }
        val res = client.get("/openapi.json")
        assertEquals(HttpStatusCode.OK, res.status)
        val paths = Json.parseToJsonElement(res.bodyAsText()).jsonObject["paths"]!!.jsonObject
        val ids = paths.values.flatMap { item ->
            item.jsonObject.filterKeys { it in METHODS }.values.map { operationId(it.jsonObject) }
        }
        assertEquals(ids.toSet().size, ids.size, "operationIds must be unique: $ids")
        assertEquals(DOCUMENTED_ROUTES, ids.size, "$ids")
    }

    private fun operationId(operation: JsonObject): String = operation["operationId"]!!.jsonPrimitive.content
}
