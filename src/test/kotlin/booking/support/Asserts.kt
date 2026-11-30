package booking.support

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import de.infix.testBalloon.framework.core.TestConfig
import de.infix.testBalloon.framework.core.aroundAll

// The kotlin.test assertion names over kotest, so the ported cases keep reading as they did.

fun <T> assertEquals(expected: T, actual: T, message: String? = null) {
    withClue(message.orEmpty()) { actual shouldBe expected }
}

fun assertTrue(actual: Boolean, message: String? = null) = assertEquals(true, actual, message)

fun assertFalse(actual: Boolean, message: String? = null) = assertEquals(false, actual, message)

fun assertNull(actual: Any?, message: String? = null) = assertEquals(null, actual, message)

fun <T : Any> assertNotNull(actual: T?, message: String? = null): T {
    withClue(message.orEmpty()) { (actual != null) shouldBe true }
    return actual!!
}

inline fun <reified T : Throwable> assertFailsWith(noinline block: () -> Unit): T = shouldThrow<T>(block)

/** What a suite does when it ends: [cleanup] its own state, then close every pool its cases opened. */
fun suiteEnd(cleanup: () -> Unit = {}): TestConfig = TestConfig.aroundAll { elementAction ->
    try {
        elementAction()
    } finally {
        cleanup()
        TestDb.closeAll()
    }
}
