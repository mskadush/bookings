package booking.support

import booking.platform.infrastructure.auth.AuthSetup
import booking.platform.infrastructure.ktor.module
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.trendyol.stove.http.HttpClientSystemOptions
import com.trendyol.stove.http.httpClient
import com.trendyol.stove.ktor.ktor
import com.trendyol.stove.postgres.PostgresqlContainerOptions
import com.trendyol.stove.postgres.PostgresqlOptions
import com.trendyol.stove.postgres.postgresql
import com.trendyol.stove.system.Stove
import com.trendyol.stove.wiremock.WireMockSystemOptions
import com.trendyol.stove.wiremock.wiremock
import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.TestSession
import de.infix.testBalloon.framework.core.aroundAll
import de.infix.testBalloon.framework.core.singleThreaded
import io.ktor.server.application.Application
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import java.net.ServerSocket

private const val DATABASE = "booking"

/** What the booted Stove systems hand to the tests: the database to make schemas in, and where the stubs listen. */
object StoveEnv {
    /** `jdbc:postgresql://host:port/booking?user=..&password=..` of the Stove Postgres; set when it has started. */
    lateinit var jdbcBase: String
    val sendgridPort: Int = freePort()
    val appPort: Int = freePort()
    val sendgridUrl: String get() = "http://127.0.0.1:$sendgridPort"

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }
}

/** The tokens of the app Stove boots: HMAC, one secret, the issuer decides customer or staff. */
private val algorithm = Algorithm.HMAC256("test-secret")
private fun auth(issuer: String): AuthSetup = { verifier(JWT.require(algorithm).withIssuer(issuer).build()) }

/**
 * The one session: boots Stove (Postgres 18, the SendGrid WireMock, the app) before the first suite and stops it
 * after the last. A class, not an object: TestBalloon's compiler plugin constructs it.
 */
class StoveTestSession :
    TestSession(
        TestConfig.singleThreaded().aroundAll { elementAction ->
            boot()
            try {
                elementAction()
            } finally {
                Stove.stop()
            }
        },
    )

// A throw from the session wrapper is reported as "no tests found", so the cause is announced on stderr first.
private suspend fun boot() {
    try {
        if (!Stove.instanceInitialized()) stove()
    } catch (failure: Throwable) {
        System.err.println("\n[stove] the suite could not start: ${failure.message}\n")
        throw failure
    }
}

private suspend fun stove() {
    Stove { }
        .with {
            httpClient { HttpClientSystemOptions(baseUrl = "http://127.0.0.1:${StoveEnv.appPort}") }
            postgresql {
                PostgresqlOptions(
                    databaseName = DATABASE,
                    username = DATABASE,
                    password = DATABASE,
                    container = PostgresqlContainerOptions(image = "postgres", tag = "18"),
                    configureExposedConfiguration = { cfg ->
                        StoveEnv.jdbcBase =
                            "jdbc:postgresql://${cfg.host}:${cfg.port}/$DATABASE?user=$DATABASE&password=$DATABASE"
                        emptyList()
                    },
                )
            }
            wiremock { WireMockSystemOptions(port = StoveEnv.sendgridPort) }
            ktor(runner = { _ -> startApp() }, withParameters = emptyList())
        }.run()
}

private fun startApp(): Application {
    val root = testRoot(
        TestDb.createOwned(),
        customerAuth = auth("customer"),
        staffAuth = auth("staff"),
        sendgridUrl = StoveEnv.sendgridUrl,
    )
    val server = embeddedServer(Netty, port = StoveEnv.appPort) { module(root) }
    server.start(wait = false)
    return server.application
}
