import org.gradle.api.artifacts.ProjectDependency

val allowedProjects = mapOf(
    ":backend" to emptySet<String>(),
    ":backend:domain" to emptySet(),
    ":backend:application" to setOf(":backend:domain"),
    ":backend:infrastructure" to setOf(":backend:domain", ":backend:application"),
    ":backend:server" to setOf(":backend:domain", ":backend:application", ":backend:infrastructure"),
)

val frameworkGroups =
    listOf(
        "org.springframework",
        "org.xerial",
        "org.hibernate",
        "jakarta.persistence",
        "org.flywaydb",
        "io.github.openfeign",
        "com.squareup.okhttp3",
        "org.jetbrains.exposed",
        "io.ktor",
    )
val directDatabaseAccess =
    listOf(
        Regex("""\b(?:java\.sql|DriverManager|PreparedStatement|CallableStatement|ResultSet|SQLiteConnection)\b"""),
        Regex("""\b(?:JdbcTemplate|JdbcOperations|NamedParameterJdbcTemplate|NamedParameterJdbcOperations|JdbcClient|SimpleJdbcCall|SimpleJdbcInsert)\b"""),
        Regex("""\b(?:createStatement|prepareStatement|prepareCall|executeQuery|executeBatch|createNativeQuery|createSQLQuery|doWork|doReturningWork)\s*\("""),
        Regex("""\bgetConnection\s*\(|\.\s*connection\b(?!-)"""),
        // Exposed runs SQL text through exec; only its DSL is allowed.
        Regex("""\bexec(?:InBatch)?\s*\("""),
        Regex("""\b(?:NativeQuery|NamedNativeQuery|NamedNativeQueries|SQLInsert|SQLUpdate|SQLDelete|SQLRestriction|JoinFormula|Formula|Subselect)\b|\bnativeQuery\s*=\s*true\b"""),
        Regex("""\bapp\.mangahappiness\.infrastructure\.storage\.(?:query|execute)\b"""),
        Regex("""(?i)\.\s*(?:query|execute)\s*\(\s*"+\s*(?:select|update|delete|insert|alter|create|pragma)\b"""),
        Regex("""(?i)"\s*(?:ALTER\s+TABLE|CREATE\s+(?:(?:TEMP|TEMPORARY|UNIQUE)\s+)*(?:TABLE|INDEX|TRIGGER|VIEW)|DROP\s+(?:TABLE|INDEX|TRIGGER|VIEW)|PRAGMA\b|INSERT\s+(?:OR\s+\w+\s+)?INTO|REPLACE\s+INTO|VACUUM\b|ATTACH\s+DATABASE)"""),
        Regex("""(?i)"\s*SELECT\b[^"\r\n]*\b(?:sqlite_schema|sqlite_master|pragma_\w+)\b"""),
    )
val innerFrameworkAccess =
    Regex(
        """\b(?:org\.springframework|jakarta\.persistence|org\.hibernate|org\.flywaydb|org\.jetbrains\.exposed|io\.ktor|javax\.sql|""" +
            """app\.mangahappiness\.(?:infrastructure|server))\b|import\s+(?:feign\.|okhttp3\.|.*runtimeprotocol)""",
    )
/** Pixel decoding and image writing in the JVM: only libvips transforms images. */
val jvmImageAccess = Regex("""\b(?:javax\.imageio|java\.awt)\b""")

fun jvmImageViolation(
    relativePath: String,
    source: String,
): Boolean = relativePath.endsWith(".kt") && "/src/main/" in relativePath && jvmImageAccess.containsMatchIn(source)

/** Outbound HTTP and WebSocket clients: Ktor's client, or the JDK client underneath it. */
val runnerClientTransport = Regex("""(?m)^import\s+(?:io\.ktor\.client\.|java\.net\.http\.)""")

fun hasDirectDatabaseAccess(source: String): Boolean = directDatabaseAccess.any { it.containsMatchIn(source) }

/**
 * The single exception to the persistence rules: the backup and restore adapter may use JDBC and
 * native SQL (`VACUUM INTO`, the snapshot copy, its secrets), and only in its own package folder.
 */
val backupSqlitePackage = "backend/infrastructure/src/main/kotlin/app/mangahappiness/infrastructure/backup/sqlite/"

fun allowsDirectDatabaseAccess(relativePath: String): Boolean =
    relativePath.startsWith(backupSqlitePackage) && relativePath.endsWith(".kt") &&
        '/' !in relativePath.removePrefix(backupSqlitePackage)

fun databaseAccessViolation(
    relativePath: String,
    source: String,
): Boolean = hasDirectDatabaseAccess(source) && !allowsDirectDatabaseAccess(relativePath)

val tableDeclaration = Regex("""(?m)^\s*(?:internal\s+|private\s+)?object\s+(\w+)\s*:\s*Table\s*\(""")
val tablesPackage = Regex("""(?m)^package\s+[\w.]+\.tables\s*$""")
val intTableId = Regex("""(?m)^\s*val\s+id\s*=\s*integer\(\s*"id"\s*\)""")

/** A production table is one `object *Table : Table(...)` per matching file in a `tables` package, with an Int `id`. */
fun hasMisplacedTable(
    fileName: String,
    source: String,
): Boolean {
    val tables = tableDeclaration.findAll(source).toList()
    if (tables.isEmpty()) return false
    val name = tables.first().groupValues[1]
    return tables.size != 1 || !name.endsWith("Table") || name != fileName.removeSuffix(".kt") ||
        !tablesPackage.containsMatchIn(source) || !intTableId.containsMatchIn(source)
}

val persistenceRuleTest =
    tasks.register("persistenceArchitectureTest") {
        group = "verification"
        doLast {
            val forbidden =
                listOf(
                    "import java.sql.Connection",
                    "val c = java.sql.DriverManager.getConnection(url)",
                    "dataSource.connection.use { db -> useExistingWrapper(db) }",
                    "import org.springframework.jdbc.core.JdbcTemplate as Queries",
                    "private fun runQuery(c: Session) = c.doReturningWork { db -> db.prepareStatement(sql) }",
                    "import app.mangahappiness.infrastructure.storage.query as fetch",
                    "em.createNativeQuery(sql)",
                    "@NamedNativeQuery(name = \"one\", query = sql)",
                    "@Query(value = sql, nativeQuery = true)",
                    """val schema = "CREATE UNIQUE INDEX fixture ON jobs(id)" """,
                    """val introspection = "SELECT * FROM pragma_table_info('jobs')" """,
                )
            val permitted =
                listOf(
                    "interface Jobs : JpaRepository<Job, String>",
                    """@Query("select j from Job j where j.id = :id")""",
                    """@Query("update Job j set j.revision = j.revision + 1 where j.id = :id")""",
                    """val options = "jdbc:sqlite:file:fixture?foreign_keys=on&journal_mode=WAL&busy_timeout=5000" """,
                    "val pool: javax.sql.DataSource",
                    "Flyway.configure().dataSource(pool).load().migrate()",
                )
            forbidden.forEach { fixture -> check(hasDirectDatabaseAccess(fixture)) { "Accepted forbidden persistence fixture: $fixture" } }
            permitted.forEach { fixture -> check(!hasDirectDatabaseAccess(fixture)) { "Rejected permitted persistence fixture: $fixture" } }
            listOf("jakarta.persistence.Entity", "org.hibernate.Session", "org.jetbrains.exposed.v1.core.Table", "io.ktor.server.routing.Route")
                .forEach { fixture -> check(innerFrameworkAccess.containsMatchIn(fixture)) { "Accepted framework reference: $fixture" } }
            listOf("exec(\"DELETE FROM jobs\")", "transaction { execInBatch(statements) }")
                .forEach { fixture -> check(hasDirectDatabaseAccess(fixture)) { "Accepted Exposed SQL text: $fixture" } }
            check(!hasDirectDatabaseAccess("JobsTable.update({ JobsTable.id eq id }) { it[revision] = revision + 1 }"))
            val table = "package storage.exposed.tables\ninternal object JobsTable : Table(\"jobs\") {\n    val id = integer(\"id\").autoIncrement()\n}"
            check(!hasMisplacedTable("JobsTable.kt", table))
            check(hasMisplacedTable("Jobs.kt", table))
            check(hasMisplacedTable("JobsTable.kt", table.replace("storage.exposed.tables", "storage.exposed.adapters")))
            check(hasMisplacedTable("JobsTable.kt", table.replace("integer(\"id\")", "text(\"id\")")))
            check(hasMisplacedTable("JobsTable.kt", "$table\ninternal object PagesTable : Table(\"pages\") {\n    val id = integer(\"id\")\n}"))
            // JDBC and native SQL pass only inside the backup adapter package, never elsewhere.
            val jdbc = "import java.sql.DriverManager\nval vacuum = \"VACUUM INTO ?\"\nval rows = exec(\"DELETE FROM jobs\")"
            val main = "backend/infrastructure/src/main/kotlin/app/mangahappiness/infrastructure"
            check(!databaseAccessViolation("$main/backup/sqlite/SqliteBackupSnapshot.kt", jdbc)) { "Rejected the backup adapter" }
            listOf(
                "$main/backup/BackupArchive.kt",
                "$main/backup/sqlite/nested/Copy.kt",
                "$main/storage/exposed/adapters/JobsAdapter.kt",
                "backend/infrastructure/src/test/kotlin/app/mangahappiness/infrastructure/backup/sqlite/Fixture.kt",
                "backend/server/src/main/kotlin/app/mangahappiness/server/backup/sqlite/Copy.kt",
            ).forEach { path -> check(databaseAccessViolation(path, jdbc)) { "Accepted JDBC outside the backup adapter: $path" } }
            listOf("import java.sql.Connection", "import org.springframework.jdbc.core.JdbcTemplate", "val s = \"VACUUM INTO 'x'\"")
                .forEach { fixture -> check(databaseAccessViolation("$main/storage/Jobs.kt", fixture)) { "Accepted outside: $fixture" } }
            // ImageIO and AWT stay out of production code; tests are free to mention them.
            listOf("import javax.imageio.ImageIO", "import java.awt.image.BufferedImage", "val white = java.awt.Color.WHITE")
                .forEach { fixture -> check(jvmImageViolation("$main/storage/Images.kt", fixture)) { "Accepted JVM imaging: $fixture" } }
            check(!jvmImageViolation("backend/infrastructure/src/test/kotlin/Images.kt", "import javax.imageio.ImageIO"))
            check(!jvmImageViolation("$main/storage/Images.kt", "import java.nio.file.Path\nval awtless = javax_imageio"))
        }
    }

val architectureCheck = tasks.register("architectureCheck") {
    group = "verification"
    description = "Verify project dependencies, backend persistence and TypeScript session ownership."
    dependsOn(persistenceRuleTest)
    doLast {
        val errors = mutableListOf<String>()
        subprojects.forEach { module ->
            module.configurations.forEach { configuration ->
                configuration.dependencies.forEach { dependency ->
                    if (dependency is ProjectDependency && dependency.path !in allowedProjects.getValue(module.path)) {
                        errors += "${module.path}: forbidden project dependency ${dependency.path}"
                    }
                    if (module.path in setOf(":backend:domain", ":backend:application") &&
                        dependency.group?.let { group -> frameworkGroups.any { group == it || group.startsWith("$it.") } } == true
                    ) {
                        errors += "${module.path}: framework/storage dependency ${dependency.group}:${dependency.name}"
                    }
                }
            }
        }
        fileTree(rootDir) {
            include("backend/**/*.kt", "backend/**/*.kts", "backend/**/*.java")
            exclude("**/build/**", "**/.gradle/**")
        }.forEach { file ->
            val text = file.readText()
            val relativePath = file.relativeTo(rootDir).invariantSeparatorsPath
            val distributionAdapter = "/infrastructure/distribution/" in relativePath
            val sessionCode =
                if (distributionAdapter) {
                    text.replace("import okhttp3.CookieJar\n", "").replace(".cookieJar(CookieJar.NO_COOKIES)", "")
                } else {
                    text
                }
            if (Regex("\\b(CookieJar|CookieManager|CookieStore)\\b|com\\.microsoft\\.playwright|org\\.openqa\\.selenium").containsMatchIn(sessionCode)) {
                errors += "$relativePath: live sessions and browsers belong to TypeScript"
            }
            if (relativePath.startsWith("backend/domain/") || relativePath.startsWith("backend/application/")) {
                if (innerFrameworkAccess.containsMatchIn(text)) {
                    errors += "$relativePath: domain/application cannot import infrastructure/frameworks"
                }
            }
        if (relativePath.startsWith("backend/domain/src/main/") && file.extension == "kt") {
            val domainPackage = "app.mangahappiness.domain"
            val declaredPackage = text.lineSequence().firstOrNull { it.startsWith("package ") }?.removePrefix("package ")
            when {
                declaredPackage == "$domainPackage.services" -> {
                    if (!file.name.endsWith("BusinessService.kt")) errors += "$relativePath: name domain services *BusinessService"
                }

                declaredPackage == "$domainPackage.models" || declaredPackage?.startsWith("$domainPackage.models.") == true -> {
                    if ("$domainPackage.services." in text) errors += "$relativePath: domain models cannot depend on domain services"
                }

                else -> errors += "$relativePath: place domain code under domain.models or domain.services"
            }
        }
            if (relativePath.startsWith("backend/server/src/") && file.extension == "kt") {
                // The server root keeps only the entry point; everything else lives in a subpackage matching its folder.
                val serverRoot = "app.mangahappiness.server"
                val declaredPackage = text.lineSequence().firstOrNull { it.startsWith("package ") }?.removePrefix("package ")?.trim()
                val folderPackage = relativePath.substringAfter("/kotlin/").substringBeforeLast('/').replace('/', '.')
                if (declaredPackage != folderPackage) {
                    errors += "$relativePath: declare package $folderPackage, matching the folder"
                } else if (declaredPackage == serverRoot && relativePath != "backend/server/src/main/kotlin/app/mangahappiness/server/ServerApplication.kt") {
                    errors += "$relativePath: only ServerApplication.kt stays in $serverRoot; place the rest in a subpackage"
                }
                if ("/src/main/" in relativePath && Regex("""\brequest\s*\.\s*path\s*\(\s*\)""").containsMatchIn(text) &&
                    !relativePath.endsWith("/server/http/ApplicationPaths.kt")
                ) {
                    // Only the deployment prefix helper reads the raw path; everything else compares applicationPath().
                    errors += "$relativePath: read the request path through applicationPath() (or receivedPath() in 5xx logs)"
                }
                if ("/src/main/" in relativePath && file.name.endsWith("Routes.kt")) {
                    // A route file opens with its route; its own requests and responses stay private at the end.
                    if (Regex("""(?m)^(?:(?:public|internal|data|enum|sealed|value|open)\s+)*(?:class|object|interface)\s""").containsMatchIn(text)) {
                        errors += "$relativePath: keep request/response types private to the route file; move shared ones to server.payloads"
                    }
                    val firstDeclaration =
                        text.lineSequence().dropWhile { !it.startsWith("import ") }.dropWhile { it.isBlank() || it.startsWith("import ") }
                            .firstOrNull { it.isNotBlank() && !it.startsWith("/**") && !it.startsWith(" *") && !it.startsWith("@") && !it.startsWith("//") }
                    if (firstDeclaration?.let { Regex("""^(?:internal\s+)?fun\s+Route\.""").containsMatchIn(it) } != true) {
                        errors += "$relativePath: start the file with its route function"
                    }
                }
            }
            val trackerAdapter = "/infrastructure/trackers/" in relativePath
            val webhookAdapter = "/infrastructure/webhooks/" in relativePath
            val releaseAdapter = "/infrastructure/runtime/releases/" in relativePath
            val outboundHttp =
                relativePath.endsWith("/infrastructure/http/OutboundClient.kt") ||
                    relativePath.endsWith("/infrastructure/http/HttpOutboundProxyProbe.kt")
            if ("/src/main/" in relativePath && runnerClientTransport.containsMatchIn(text) &&
                !distributionAdapter && !trackerAdapter && !webhookAdapter && !releaseAdapter && !outboundHttp
            ) {
                // The runner speaks over stdio: no Kotlin HTTP client reaches it.
                errors += "$relativePath: HTTP clients belong to the repository distribution, runner release, tracker or webhook adapters"
            }
            if (releaseAdapter &&
                Regex("""\b(?:RuntimeSourceAdapter|SourceRuntime|RunnerConnection|RunnerOperations)\b|io\.ktor\.client\.plugins\.websocket""")
                    .containsMatchIn(text)
            ) {
                errors += "$relativePath: runner release adapters cannot access source execution"
            }
            if (trackerAdapter &&
                Regex("""\b(?:RuntimeSourceAdapter|SourceRuntime|RunnerGateway|PlaywrightBrowserController)\b|io\.ktor\.client\.plugins\.websocket""")
                    .containsMatchIn(text)
            ) {
                errors += "$relativePath: tracker adapters cannot access source execution, the runner or browsers"
            }
            if (distributionAdapter &&
                Regex("""\b(?:RuntimeSourceAdapter|SourceRuntime|PlaywrightBrowserController)\b|io\.ktor\.client\.plugins\.websocket""")
                    .containsMatchIn(text)
            ) {
                errors += "$relativePath: repository distribution cannot access source execution or browsers"
            }
            if (relativePath.endsWith("/SourceRepositoryService.kt") &&
                Regex("""\b(?:SourcePackageRuntime|SourceRuntime|RunnerGateway)\b""").containsMatchIn(text)
            ) {
                errors += "$relativePath: repository management cannot invoke the runner"
            }
            if (databaseAccessViolation(relativePath, text)) {
                errors += "$relativePath: use the Exposed DSL or a Flyway SQL resource for database access"
            }
            if (jvmImageViolation(relativePath, text)) {
                errors += "$relativePath: only libvips transforms images; do not use javax.imageio or java.awt in production code"
            }
            if (file.extension == "kt" && "/src/main/" in relativePath && hasMisplacedTable(file.name, text)) {
                errors += "$relativePath: declare one object *Table with an Int id per file, named after it, in a tables package"
            }
        }
        check(errors.isEmpty()) { errors.joinToString("\n") }
        println("Backend architecture: module dependencies and session ownership passed.")
    }
}

allprojects {
    tasks.matching { it.name == "check" }.configureEach {
        dependsOn(architectureCheck)
    }
}
