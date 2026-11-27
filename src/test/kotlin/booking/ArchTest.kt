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
        "\\b(OpeningHours|Closures|AdvisorShifts|AdvisorSkills|Advisors)\\.(insert|insertIgnore|upsert|update|deleteWhere)\\b",
    )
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
                    assertTrue(chunk.startsWith("fun BranchTx."), "write outside a BranchTx function: ${chunk.lines().first()}")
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
    fun `reassign and schedule services import no Exposed`() {
        for (file in sources.filter { it.name in setOf("ReassignService.kt", "ScheduleService.kt", "AdvisorService.kt") }) {
            assertTrue("org.jetbrains.exposed" !in file.readText(), "${file.name} imports Exposed")
        }
    }
}
