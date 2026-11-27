package booking

import booking.modules.booking.outbound.persistence.BranchTx
import booking.modules.booking.outbound.persistence.models.AdvisorShifts
import booking.modules.booking.outbound.persistence.models.AdvisorSkills
import booking.modules.booking.outbound.persistence.models.Advisors
import booking.modules.booking.outbound.persistence.models.Branches
import booking.modules.booking.outbound.persistence.models.Closures
import booking.modules.booking.outbound.persistence.models.OpeningHours
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Source scans: nothing writes the schedule, or locks a branch, outside the lock code. */
class ArchTest {
    private val sources = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.toList()

    private val scheduleWrite = Regex(
        "\\b(OpeningHours|Closures|AdvisorShifts|AdvisorSkills|Advisors)\\." +
            "(insert|insertIgnore|upsert|update|deleteWhere)\\b",
    )
    private val outboxWrite = Regex("\\b(Outbox|Audit)\\.insert\\b")
    private val builds = Regex("(?<![A-Za-z])BranchTx\\(")
    private val branchLock = Regex("Branches\\b[^\\n]*\\n?[^\\n]*\\.forUpdate")

    @Test
    fun `schedule tables are written only by BranchTx functions of the schedule repositories`() {
        assertTrue(sources.isNotEmpty())
        for (file in sources) {
            val writes = scheduleWrite.findAll(file.readText()).toList()
            if (file.name !in setOf("ScheduleRepository.kt", "AdvisorRepository.kt")) {
                assertEquals(emptyList(), writes.map { it.value }, "${file.name} writes a schedule table")
            } else {
                val chunks = file.readText().split(Regex("(?m)^(?=(private |internal )?fun )"))
                for (chunk in chunks.filter { scheduleWrite.containsMatchIn(it) }) {
                    val first = chunk.lines().first()
                    assertTrue(chunk.startsWith("fun BranchTx."), "write outside a BranchTx function: $first")
                }
            }
        }
    }

    @Test
    fun `only BranchLock locks the branch row and builds a BranchTx`() {
        for (file in sources.filter { it.name != "BranchLock.kt" }) {
            val text = file.readText()
            assertTrue(!branchLock.containsMatchIn(text), "${file.name} locks a branch row")
            assertTrue(!builds.containsMatchIn(text), "${file.name} builds a BranchTx")
        }
    }

    @Test
    fun `no file in domain imports Exposed`() {
        val domain = sources.filter { "/domain/" in it.path }
        assertTrue(domain.size > 1)
        for (file in domain) {
            assertTrue("org.jetbrains.exposed" !in file.readText(), "${file.name} imports Exposed")
        }
    }

    @Test
    fun `the outbox and audit tables are written only by their repositories`() {
        for (file in sources.filter { it.name != "OutboxRepository.kt" && it.name != "AuditRepository.kt" }) {
            assertTrue(!outboxWrite.containsMatchIn(file.readText()), "${file.name} writes the outbox or audit")
        }
    }

    @Test
    fun `collaborators are constructed only in the wiring files`() {
        val suffixes = "Service|Repository|Client|Publisher|Boot|Listener|Policies"
        val names = "BranchLock|BranchNotificationSource|[A-Z]\\w*($suffixes)"
        val ctor = Regex("""\b($names)\(""")
        val declaration = Regex("""^\s*(\*|//|import )|\b(class|fun|object|interface) """)
        val wiring = sources.filter { !it.name.endsWith("Wiring.kt") && it.name != "CompositionRoot.kt" }
        for (file in wiring) {
            file.readLines().filter { !declaration.containsMatchIn(it) }.forEach {
                assertTrue(!ctor.containsMatchIn(it), "${file.name} constructs a collaborator: ${it.trim()}")
            }
        }
    }
}
