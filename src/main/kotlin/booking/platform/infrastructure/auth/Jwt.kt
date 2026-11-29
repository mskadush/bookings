package booking.platform.infrastructure.auth

import booking.models.PermissionSet
import com.auth0.jwk.Jwk
import com.auth0.jwk.JwkException
import com.auth0.jwk.JwkProvider
import com.auth0.jwk.JwkProviderBuilder
import com.auth0.jwk.SigningKeyNotFoundException
import com.auth0.jwt.JWT
import com.auth0.jwt.interfaces.Payload
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.AuthenticationChecked
import io.ktor.server.auth.AuthenticationStrategy
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTAuthenticationProvider
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.auth.principal
import io.ktor.http.auth.HttpAuthHeader
import io.ktor.server.request.parseAuthorizationHeader
import io.ktor.server.routing.Route
import io.ktor.util.AttributeKey
import za.skadush.framework.context.RequestContext
import za.skadush.framework.context.RoleVocabulary
import za.skadush.framework.http.Caller
import za.skadush.framework.http.EdgeAttributes
import za.skadush.framework.models.ModulithException
import java.net.URI

/** How one token provider verifies tokens. Production uses [jwks]; tests use a fixed key. */
typealias AuthSetup = JWTAuthenticationProvider.Config.() -> Unit

/** A verified token: the subject, the provider it came from ([kind]), the permission sets it claims and its email. */
class KindedPrincipal(val subject: String, val kind: String, val permissionSets: Set<PermissionSet>, val email: String?)

/**
 * The permission sets the caller's token claims. The identity provider calls the claim `roles` and the framework's
 * context calls it `roles` too; this file is the only place that says so.
 */
val RequestContext.permissionSets: Set<PermissionSet> get() = roles.map(::PermissionSet).toSet()

/** The edge kit's vocabulary of the claim the identity provider sends. */
fun claimVocabulary() = RoleVocabulary()

private val EmailKey = AttributeKey<String>("booking.customer.email")

// A key lookup that fails for any reason means this provider cannot vouch for the token: no key, so no caller (401).
private class LenientKeys(private val inner: JwkProvider) : JwkProvider {
    override fun get(keyId: String?): Jwk = try {
        inner.get(keyId)
    } catch (e: SigningKeyNotFoundException) {
        throw e
    } catch (e: JwkException) {
        throw SigningKeyNotFoundException("Key lookup failed for $keyId", e)
    }
}

// The issuer a bearer token names, read without verifying it; null when there is no parseable bearer token.
private fun ApplicationCall.claimedIssuer(): String? = runCatching {
    val header = request.parseAuthorizationHeader() as? HttpAuthHeader.Single
    header?.let { JWT.decode(it.blob).issuer }
}.getOrNull()

/**
 * Verifies tokens against a JWKS endpoint, an issuer name and the audience this API answers to. The provider skips any
 * token that names another issuer, so it never fetches keys for tokens it cannot own.
 */
fun jwks(issuer: String, url: String, audience: String): AuthSetup = {
    skipWhen { call -> call.claimedIssuer()?.let { it != issuer } == true }
    verifier(LenientKeys(JwkProviderBuilder(URI(url).toURL()).build()), issuer) { withAudience(audience) }
}

// A token without a subject is no identity; the permission sets claim counts for staff only.
private fun principalOf(payload: Payload, kind: String): KindedPrincipal? {
    val subject = payload.subject ?: return null
    val claimed = payload.getClaim("roles").asList(String::class.java).orEmpty().map(::PermissionSet).toSet()
    val sets = if (kind == STAFF) claimed else emptySet()
    return KindedPrincipal(subject, kind, sets, payload.getClaim("email").asString())
}

/** Two providers: bank customers and Entra staff. Which one may call a route is a policy, not a provider. */
fun Application.installAuth(customer: AuthSetup, staff: AuthSetup) {
    install(Authentication) {
        jwt(CUSTOMER) {
            customer()
            validate { principalOf(it.payload, CUSTOMER) }
        }
        jwt(STAFF) {
            staff()
            validate { principalOf(it.payload, STAFF) }
        }
    }
}

// Hands the verified principal to the edge kit as its Caller; a call with no valid token carries none.
private val CallerBridge = createRouteScopedPlugin("CallerBridge") {
    on(AuthenticationChecked) { call ->
        call.principal<KindedPrincipal>()?.let { who ->
            call.attributes.put(
                EdgeAttributes.Caller,
                Caller(who.subject, who.permissionSets.map { it.name }.toSet(), ORG_ID, null, kind = who.kind),
            )
            who.email?.let { call.attributes.put(EmailKey, it) }
        }
    }
}

/**
 * Routes in [build] see the caller of either provider. A missing or invalid token passes through as no caller, so the
 * edge kit answers 401 for a route that needs one; which kind may call is the route's policy.
 */
fun Route.signedIn(build: Route.() -> Unit) {
    authenticate(CUSTOMER, STAFF, strategy = AuthenticationStrategy.Optional) {
        install(CallerBridge)
        build()
    }
}

/** The verified customer's email claim, needed only to create the customer row on first sight. */
fun ApplicationCall.customerEmail(): String =
    attributes.getOrNull(EmailKey) ?: throw ModulithException(
        statusCode = HttpStatusCode.Unauthorized,
        errorCode = "bad_token",
        displayMessage = "Sign in again.",
        message = "Customer token carries no email claim",
    )
