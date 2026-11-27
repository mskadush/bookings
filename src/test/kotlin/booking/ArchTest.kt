package booking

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
    fun `schedule tables are written only by BranchTx functions in Schedule`() {
        assertTrue(sources.isNotEmpty())
        for (file in sources) {
            val writes = scheduleWrite.findAll(file.readText()).toList()
            if (file.name != "Schedule.kt") {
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
}
