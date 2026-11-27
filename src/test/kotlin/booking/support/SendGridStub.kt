package booking.support

import com.github.tomakehurst.wiremock.client.WireMock
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo

private const val SEND = "/v3/mail/send"

/** The Stove WireMock standing in for SendGrid: answers with [status] after [delayMillis], and lists what it got. */
class SendGridStub {
    private val wiremock = WireMock("127.0.0.1", StoveEnv.sendgridPort)
    val url: String = StoveEnv.sendgridUrl

    var status: Int = DEFAULT_STATUS
        set(value) {
            field = value
            register()
        }

    var delayMillis: Int = 0
        set(value) {
            field = value
            register()
        }

    /** The `Authorization` header and body of every send, oldest first. */
    val requests: List<Pair<String?, String>>
        get() = wiremock.find(postRequestedFor(urlEqualTo(SEND)))
            .map { it.getHeader("Authorization") to it.bodyAsString }

    init {
        register()
    }

    /** Forgets the requests and answers 202 immediately again. */
    fun reset() {
        wiremock.resetRequests()
        status = DEFAULT_STATUS
        delayMillis = 0
    }

    private fun register() {
        wiremock.resetMappings()
        wiremock.register(post(urlEqualTo(SEND)).willReturn(aResponse().withStatus(status).withFixedDelay(delayMillis)))
    }

    private companion object {
        const val DEFAULT_STATUS = 202
    }
}
