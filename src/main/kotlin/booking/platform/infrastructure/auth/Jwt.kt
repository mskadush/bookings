package booking.platform.infrastructure.auth

import booking.platform.infrastructure.ktor.refusal
import com.auth0.jwk.JwkProviderBuilder
import com.auth0.jwt.interfaces.Payload
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.Application
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.AuthenticationChecked
import io.ktor.server.auth.AuthenticationStrategy
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTAuthenticationProvider
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.auth.principal
import io.ktor.server.routing.Route
import io.ktor.util.AttributeKey
import za.skadush.framework.http.Caller
import za.skadush.framework.http.EdgeAttributes
import java.net.URI

/** How one token provider verifies tokens. Production uses [jwks]; tests use a fixed key. */
typealias AuthSetup = JWTAuthenticationProvider.Config.() -> Unit

// TODO: MS - Let's abolish the term "role" (we prefer permission sets, so rbac doesn't leak into the way we write code.)
/** A verified token: the subject, the provider it came from ([kind]), the roles it claims and its email claim. */
class KindedPrincipal(val subject: String, val kind: String, val roles: Set<String>, val email: String?)

private val EmailKey = AttributeKey<String>("booking.customer.email")

/** Verifies tokens against a JWKS endpoint, an issuer name and the audience this API answers to. */
fun jwks(issuer: String, url: String, audience: String): AuthSetup = {
    verifier(JwkProviderBuilder(URI(url).toURL()).build(), issuer) { withAudience(audience) }
}

// A token without a subject is no identity; the roles claim counts for staff only.
private fun principalOf(payload: Payload, kind: String): KindedPrincipal? {
    val subject = payload.subject ?: return null
    val claimed = payload.getClaim("roles").asList(String::class.java).orEmpty().toSet()
    val roles = if (kind == STAFF) claimed else emptySet()
    return KindedPrincipal(subject, kind, roles, payload.getClaim("email").asString())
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
                Caller(who.subject, who.roles, ORG_ID, null, kind = who.kind),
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
    attributes.getOrNull(EmailKey) ?: throw refusal(HttpStatusCode.Unauthorized, "bad_token")
