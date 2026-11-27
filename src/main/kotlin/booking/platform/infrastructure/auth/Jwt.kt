package booking.platform.infrastructure.auth

import booking.platform.infrastructure.ktor.refusal
import com.auth0.jwk.JwkProviderBuilder
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.jwt.JWTAuthenticationProvider
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.auth.principal
import za.skadush.framework.context.OriginAdapter
import za.skadush.framework.context.Principal
import za.skadush.framework.context.RequestContext
import java.net.URI
import java.util.UUID

/** How one token provider verifies tokens. Production uses [jwks]; tests use a fixed key. */
typealias AuthSetup = JWTAuthenticationProvider.Config.() -> Unit

/** Verifies tokens against a JWKS endpoint, an issuer name and the audience this API answers to. */
fun jwks(issuer: String, url: String, audience: String): AuthSetup = {
    verifier(JwkProviderBuilder(URI(url).toURL()).build(), issuer) { withAudience(audience) }
}

/** Two providers: bank customers and Entra staff. Branch-level staff checks are plan item W7. */
fun Application.installAuth(customer: AuthSetup, staff: AuthSetup) {
    install(Authentication) {
        jwt("customer") {
            customer()
            validate { JWTPrincipal(it.payload) }
        }
        jwt("staff") {
            staff()
            validate { JWTPrincipal(it.payload) }
        }
    }
}

/** The verified customer's email claim, needed only to create the customer row on first sight. */
fun ApplicationCall.customerEmail(): String =
    principal<JWTPrincipal>()?.payload?.getClaim("email")?.asString()
        ?: throw refusal(HttpStatusCode.Unauthorized, "bad_token")

/** The context of this call: the verified subject as [kind], and for staff the roles claimed in the token. */
fun ApplicationCall.requestContext(kind: String): RequestContext {
    val payload = principal<JWTPrincipal>()?.payload
    val subject = payload?.subject ?: throw refusal(HttpStatusCode.Unauthorized, "bad_token")
    val claimed = payload.getClaim("roles").asList(String::class.java).orEmpty().toSet()
    val roles = if (kind == STAFF) claimed else emptySet()
    return RequestContext(
        userId = subject,
        orgId = ORG_ID,
        requestId = UUID.randomUUID().toString(),
        originAdapter = OriginAdapter.REST,
        roles = roles,
        caller = Principal(subject, kind),
    )
}
