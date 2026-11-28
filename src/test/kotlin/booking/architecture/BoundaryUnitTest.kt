package booking.architecture

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.declaration.KoFileDeclaration
import de.infix.testBalloon.framework.core.testSuite
import io.kotest.matchers.shouldBe

private val main: List<KoFileDeclaration> = Konsist.scopeFromDirectory("src/main/kotlin").files
private val models: List<KoFileDeclaration> = Konsist.scopeFromDirectory("api-model/src/main/kotlin").files

private fun KoFileDeclaration.inLayer(layer: String) = "/modules/booking/$layer/" in path
private fun KoFileDeclaration.importNames() = imports.map { it.name }
private fun KoFileDeclaration.code() = text.lines().filterNot {
    it.trimStart().let { line -> line.startsWith("*") || line.startsWith("/*") || line.startsWith("//") }
}

private fun List<KoFileDeclaration>.codeLines(match: Regex) =
    flatMap { f -> f.code().filter { match.containsMatchIn(it) }.map { "${f.name}: ${it.trim()}" } }

private val DRIVERS =
    listOf("org.jetbrains.exposed", "java.sql", "javax.sql", "org.postgresql", "com.zaxxer", "io.ktor.server")
private val SCHEDULE_WRITE = Regex(
    "\\b(OpeningHours|Closures|AdvisorShifts|AdvisorSkills|Advisors)\\." +
        "(insert|insertIgnore|upsert|update|deleteWhere)\\b",
)
private val SCHEDULE_REPOSITORIES = setOf("ScheduleRepository", "AdvisorRepository")
private val BUILDS_BRANCH_TX = Regex("(?<![A-Za-z])(BranchTx|ReadTx)\\(")
private val LOCKS_BRANCH = Regex("Branches\\b[^\\n]*\\n?[^\\n]*\\.for(Update|Share)")
private val ROW_LOCK = Regex("\\.forUpdate\\(|ForShare")
private val OUTBOX_WRITE = Regex("\\b(Outbox|Audit)\\.insert\\b")
private val CONSTRUCTOR_NAMES =
    "BranchLock|BranchNotificationSource|[A-Z]\\w*(Service|Repository|Client|Publisher|Boot|Listener|Policies)"
private val CONSTRUCTOR = Regex("""\b($CONSTRUCTOR_NAMES)\(""")
private val DECLARATION = Regex("""^\s*(\*|//|import )|\b(class|fun|object|interface) """)
private val PLACED = Regex(
    "^booking/([A-Za-z]+|modules/booking/(domain|domain/models|inbound/http|inbound/http/models|" +
        "inbound/http/resources|inbound/events|outbound/persistence|outbound/persistence/models|" +
        "outbound/events|outbound/mail)/[A-Za-z]+|platform/infrastructure/[a-z]+(/[a-z]+)?/[A-Za-z]+)\\.kt$",
)
private val DOMAIN_CLASSES = Regex("(.*Service|AuthorizerBoot|Held)")
private val HANDLER_STATUSES =
    Regex("HttpStatusCode\\.(NotFound|BadRequest|UnprocessableEntity|Forbidden|Unauthorized)")
private val EXCEPTION_STATUS = Regex("statusCode\\s*=\\s*HttpStatusCode\\.(\\w+)")
private val STDLIB_ERRORS = Regex("(?<![.\\w])error\\(|throw\\s+(IllegalStateException|IllegalArgumentException)")
private val LOG_NOISE = Regex("\\blog\\.(info|debug)\\b")
private val VERB = Regex("^\\s*(rest|restBody|stream)(<\\w+>)?\\(")
private val VERB_WITH_ACCESS =
    Regex("^\\s*(rest|restBody|stream)(<\\w+>)?\\(.*\\b(customers|staffOnly|serviceChecks)\\b")
private val ROUTING_BUILDERS =
    Regex("^(io\\.ktor\\.server\\.routing|za\\.skadush\\.framework\\.http)\\.(get|post|put|delete|sse)$")
private val CTX_FIRST = Regex("suspend fun (\\w+)\\((?!\\s*ctx: RequestContext)")
private val MUTATING_SERVICES =
    setOf("AdvisorService", "ScheduleService", "BookingChangeService", "BookingConfirmService")
private val AUTHORIZED_SERVICES =
    setOf(
        "ScheduleService", "AdvisorService", "CalendarService", "BranchEventsService", "BookingChangeService",
        "AvailabilityService", "BookingConfirmService",
    )
private val ASKS_AUTHORIZER = listOf("access.ensure(", "inBranchOf(", "cancelAs(", "change(ctx")
private val STRING_LITERAL = Regex("\"(\\\\.|[^\"\\\\])*\"")
private val ROLE_WORD = Regex("(?i)role")
private val MESSAGE_ARGUMENT = Regex("(?<![A-Za-z.])message\\s*=\\s*([^\\n]*)")
private val PLAIN_LITERAL = Regex("^\"[^\"$\\\\]*\",?$")
private val PAGE_PARAMETERS = setOf("window", "limit")
private val SYSTEM_ENTRY_POINTS = setOf("OutboxMain", "BookingListener")

/**
 * Documented exceptions to the layout rules, each a file that crosses a layer on purpose:
 * - `PgRanges` maps the domain `Span` to a Postgres range column.
 * - `ApiServer` mounts the module's routes: the platform server is the only place that does.
 */
private val PLATFORM_MAY_IMPORT_MODULES = setOf("PgRanges", "ApiServer")

private fun misplaced() = main.filterNot { PLACED.matches(it.path.substringAfter("src/main/kotlin/")) }.map { it.path }

private fun domainImportsInbound() = main.filter { it.inLayer("domain") }
    .filter { f -> f.importNames().any { ".inbound." in it } }.map { it.name }

private fun platformImportsModules() =
    main.filter { "/platform/" in it.path && it.name !in PLATFORM_MAY_IMPORT_MODULES }
        .filter { f -> f.importNames().any { it.startsWith("booking.modules") } }.map { it.name }

private fun domainDataOutsideModels() =
    main.filter { it.inLayer("domain") && !it.inLayer("domain/models") }.flatMap { f ->
        f.classes(includeNested = false).filter { !DOMAIN_CLASSES.matches(it.name) }.map { "${f.name}: ${it.name}" }
    } + main.filter { it.inLayer("domain") || it.inLayer("inbound") || it.inLayer("outbound") }
        .filter { f -> f.code().any { it.trimStart().startsWith("data class") } }.map { "${it.name}: data class" }

private fun driverImports(files: List<KoFileDeclaration>, extra: List<String> = emptyList()) = files.flatMap { f ->
    f.importNames().filter { n -> (DRIVERS + extra).any { n.startsWith(it) } }.map { "${f.name}: $it" }
}

private fun branchLocking() = main.filter { it.name != "BranchLock" }
    .filter { BUILDS_BRANCH_TX.containsMatchIn(it.text) || LOCKS_BRANCH.containsMatchIn(it.text) }.map { it.name }

private fun rowLocks() = main.filter { ROW_LOCK.containsMatchIn(it.text) }
    .filter { !it.inLayer("outbound/persistence") || (it.name != "BranchLock" && "ForShare" in it.text) }
    .map { it.name }

private fun scheduleWrites(): List<String> {
    val writers = main.flatMap { it.functions() }.filter { SCHEDULE_WRITE.containsMatchIn(it.text) }
    val misplacedWrites = writers.filter {
        it.containingFile.name !in SCHEDULE_REPOSITORIES || it.receiverType?.name != "BranchTx"
    }.map { "${it.containingFile.name}: ${it.name}" }
    val outsideFunctions = main.filter { f ->
        SCHEDULE_WRITE.containsMatchIn(f.text) && f.functions().none { SCHEDULE_WRITE.containsMatchIn(it.text) }
    }.map { "${it.name}: write outside a function" }
    return misplacedWrites + outsideFunctions
}

private fun outboxWrites() = main.filter { it.name != "OutboxRepository" && it.name != "AuditRepository" }
    .filter { OUTBOX_WRITE.containsMatchIn(it.text) }.map { it.name }

private fun constructedOutsideWiring() = main.filter { !it.name.endsWith("Wiring") && it.name != "CompositionRoot" }
    .flatMap { f ->
        f.text.lines().filter { !DECLARATION.containsMatchIn(it) && CONSTRUCTOR.containsMatchIn(it) }
            .map { "${f.name}: ${it.trim()}" }
    }

private fun domainStatuses() = main.filter { it.inLayer("domain") }.flatMap { f ->
    EXCEPTION_STATUS.findAll(f.text).map { it.groupValues[1] }
        .filter { it != "Conflict" && it != "InternalServerError" }.map { "${f.name}: $it" }.toList()
}

private fun layerCodes() = main.filter { it.inLayer("domain") || it.inLayer("outbound") || it.inLayer("inbound") }
    .codeLines(HANDLER_STATUSES)

private fun logging() = main.flatMap { f ->
    f.code().filter { LOG_NOISE.containsMatchIn(it) || ("log.error" in it && f.name != "ErrorGlue") }
        .map { "${f.name}: ${it.trim()}" }
}

private fun intentionalNote(): List<String> {
    val file = main.single { it.name == "StaffAccessService" }
    return if ("intentional" in file.text) emptyList() else listOf("StaffAccessService lacks the intentional note")
}

private fun verbsWithoutAccess() = main.filter { it.inLayer("inbound") }.flatMap { f ->
    f.text.lines().filter { VERB.containsMatchIn(it) && !VERB_WITH_ACCESS.containsMatchIn(it) }
        .map { "${f.name}: ${it.trim()}" }
}

private fun routingBuilders() = main.filter { it.inLayer("inbound") }.flatMap { f ->
    f.importNames().filter { ROUTING_BUILDERS.matches(it) }.map { "${f.name}: $it" }
}

private fun serviceFunctionsWithoutCtx() = main.filter { it.inLayer("domain") && it.name in MUTATING_SERVICES }
    .flatMap { f -> CTX_FIRST.findAll(f.text).map { "${f.name}: ${it.groupValues[1]}" }.toList() }

// The identity provider's claim is the one place that may say role; the code speaks of permission sets.
private fun roleVocabulary() = main.filter { it.name != "Jwt" }.flatMap { f ->
    f.code().filter { ROLE_WORD.containsMatchIn(it.replace(STRING_LITERAL, "\"\"")) }.map { "${f.name}: ${it.trim()}" }
}

// Messages are grepped to find their throw site, so each is a plain literal that appears once.
private fun exceptionMessages(): List<String> {
    val all = main.filter { "ModulithException(" in it.text }.flatMap { f ->
        MESSAGE_ARGUMENT.findAll(f.text).map { f.name to it.groupValues[1].trim() }.toList()
    }
    val notLiteral = all.filterNot { PLAIN_LITERAL.matches(it.second) }.map { "${it.first}: ${it.second}" }
    val repeated = all.groupBy { it.second }.filterValues { it.size > 1 }.map { "repeated: ${it.key}" }
    return notLiteral + repeated
}

// A domain model checks its own field constraints when built, so a broken one never travels further.
private fun uncheckedDomainModels() = main.filter { it.inLayer("domain/models") }.flatMap { f ->
    f.classes(includeNested = false)
        .filterNot { Regex("\\b(sealed|abstract|enum)\\s+class\\s+${it.name}\\b").containsMatchIn(it.text) }
        .filterNot { "@Serializable" in it.text && "requireValidDomain(serializer(), this)" in it.text }
        .map { "${f.name}: ${it.name}" }
}

// A repository never returns an unbounded list: it takes the page window or a batch limit.
private fun unboundedLists() = main.filter { it.inLayer("outbound/persistence") }.flatMap { f ->
    f.functions().filter { it.returnType?.name == "List" && it.parameters.none { p -> p.name in PAGE_PARAMETERS } }
        .map { "${f.name}: ${it.name}" }
}

// The authorizer is asked at the entry of every public service function, or of the helper that wraps it.
private fun functionsWithoutAuthorizer() = main.filter { it.inLayer("domain") && it.name in AUTHORIZED_SERVICES }
    .flatMap { f ->
        f.functions().filter { it.hasPublicOrDefaultModifier }
            .filterNot { fn -> ASKS_AUTHORIZER.any { it in fn.text } }.map { "${f.name}: ${it.name}" }
    }

private fun forSystemUses() = main.filter { "forSystem" in it.text && it.name !in SYSTEM_ENTRY_POINTS }.map { it.name }

private fun eventFiles() = main.filter { it.inLayer("domain/models") }.flatMap { f ->
    val classes = f.classes(includeNested = false)
    val named = classes.filter { it.name.endsWith("Event") }
    when {
        f.name.endsWith("Event") && !(classes.size == 1 && classes.single().name == f.name) ->
            listOf("${f.name}: ${classes.map { it.name }}")
        else -> named.filter { it.name != f.name }.map { "${f.name}: ${it.name}" }
    }
}

/** Every rule is a list of offenders; a rule holds when its list is empty. */
val boundaryRules: Map<String, () -> List<String>> = linkedMapOf(
    "layout:file-is-placed" to ::misplaced,
    "layout:domain-no-inbound" to ::domainImportsInbound,
    "layout:platform-no-module" to ::platformImportsModules,
    "layout:domain-data-in-models" to ::domainDataOutsideModels,
    "layout:module-via-domain" to {
        main.filter { it.inLayer("inbound") }.filter { f -> f.importNames().any { ".outbound." in it } }.map { it.name }
    },
    "layout:domain-no-driver" to { driverImports(main.filter { it.inLayer("domain") }) },
    "layout:no-driver-in-models" to { driverImports(models, listOf("io.ktor")) },
    "invariant-1:only-BranchLock-builds-BranchTx-and-ReadTx-and-locks-branches" to ::branchLocking,
    "invariant-4:row-locks-only-in-persistence-and-FOR-SHARE-only-in-BranchLock" to ::rowLocks,
    "invariant-2:schedule-writes-only-in-BranchTx-functions-of-the-schedule-repositories" to ::scheduleWrites,
    "invariant-3:outbox-and-audit-written-only-by-their-repositories" to ::outboxWrites,
    "wiring:collaborators-built-only-in-wiring-files" to ::constructedOutsideWiring,
    "errors:domain-exceptions-are-conflict-or-internal" to ::domainStatuses,
    "errors:no-handler-status-codes-in-layers" to ::layerCodes,
    "errors:no-stdlib-error-throws" to { main.codeLines(STDLIB_ERRORS) },
    "logging:log-error-only-in-ErrorGlue-and-no-info-or-debug" to ::logging,
    "errors:staff-booking-lookup-is-marked-intentional" to ::intentionalNote,
    "inbound:every-verb-has-an-access" to ::verbsWithoutAccess,
    "inbound:no-routing-builders-imported" to ::routingBuilders,
    "services:mutating-service-functions-take-ctx-first" to ::serviceFunctionsWithoutCtx,
    "services:forSystem-only-in-system-entry-points" to ::forSystemUses,
    "naming:role-only-in-Jwt" to ::roleVocabulary,
    "errors:exception-message-is-a-unique-literal" to ::exceptionMessages,
    "models:every-domain-model-validates-itself-in-init" to ::uncheckedDomainModels,
    "services:functions-ask-the-authorizer-first" to ::functionsWithoutAuthorizer,
    "persistence:list-functions-take-a-window-or-limit" to ::unboundedLists,
    "events:one-event-class-per-file-ending-Event" to ::eventFiles,
)

/** Layer rules, the write invariants, and the code-shape checks, over the production sources: one test per rule. */
val BoundaryUnitTest by testSuite("boundary") {
    boundaryRules.forEach { (rule, offenders) ->
        test(rule) {
            (main.size > 50) shouldBe true // the scan found the sources, so an empty list means the rule holds
            offenders() shouldBe emptyList<String>()
        }
    }
}
