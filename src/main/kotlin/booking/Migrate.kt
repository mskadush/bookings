package booking

import java.io.File
import java.net.JarURLConnection
import java.sql.Connection

private const val DIR = "db/migration"
private const val LOCK_KEY = 727_274
private val NAME = Regex("V\\d{14}__\\w+\\.sql")

private fun migrationSql(): Map<String, String> {
    val loader = Thread.currentThread().contextClassLoader
    val dir = checkNotNull(loader.getResource(DIR)) { "no $DIR on the classpath" }
    val names = if (dir.protocol == "jar") {
        (dir.openConnection() as JarURLConnection).jarFile.entries().asSequence()
            .map { it.name }.filter { it.startsWith("$DIR/") && it.endsWith(".sql") }
            .map { it.substringAfterLast('/') }.toList()
    } else {
        File(dir.toURI()).list().orEmpty().filter { it.endsWith(".sql") }
    }
    return names.sorted().associateWith { name ->
        require(NAME.matches(name)) { "bad migration name $name" }
        val stream = checkNotNull(loader.getResourceAsStream("$DIR/$name")) { "cannot read $name" }
        stream.use { it.readBytes().decodeToString() }
    }
}

private fun Connection.applyMigration(name: String, sql: String) {
    autoCommit = false
    var committed = false
    try {
        createStatement().use { it.execute(sql) }
        update("INSERT INTO schema_migration (version) VALUES (?)", name)
        commit()
        committed = true
    } finally {
        if (!committed) rollback()
        autoCommit = true
    }
}

/** Applies unapplied `V<timestamp>__name.sql` files in name order. */
fun Db.migrate() = ds.connection.use { c ->
    // Two API instances may start together; the advisory lock makes one wait.
    c.createStatement().use { it.execute("SELECT pg_advisory_lock($LOCK_KEY)") }
    try {
        c.update("CREATE TABLE IF NOT EXISTS schema_migration (version text PRIMARY KEY)")
        val done = c.query("SELECT version FROM schema_migration") { it.getString(1) }.toSet()
        migrationSql().filterKeys { it !in done }.forEach { (name, sql) -> c.applyMigration(name, sql) }
    } finally {
        c.createStatement().use { it.execute("SELECT pg_advisory_unlock($LOCK_KEY)") }
    }
}
