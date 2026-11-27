package booking.platform.infrastructure.auth

import booking.modules.booking.domain.models.Caller
import booking.platform.infrastructure.ktor.ApiError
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
import java.net.URI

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

/** The customer from the verified token. */
fun ApplicationCall.caller(): Caller {
    val payload = principal<JWTPrincipal>()?.payload
    val subject: String? = payload?.subject
    val email: String? = payload?.getClaim("email")?.asString()
    if (subject == null || email == null) throw ApiError(HttpStatusCode.Unauthorized, "bad_token")
    return Caller(subject, email)
}
