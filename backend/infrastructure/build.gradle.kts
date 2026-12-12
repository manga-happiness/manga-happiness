plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

dependencies {
    implementation(project(":backend:domain"))
    implementation(project(":backend:application"))
    implementation("org.flywaydb:flyway-core:12.11.0")
    implementation("com.zaxxer:HikariCP:7.1.0")
    implementation("org.slf4j:slf4j-api:2.0.20")
    implementation("org.xerial:sqlite-jdbc:3.54.1.0")
    implementation("com.samskivert:jmustache:1.16")
    implementation(platform("org.jetbrains.exposed:exposed-bom:1.6.1"))
    implementation("org.jetbrains.exposed:exposed-core")
    implementation("org.jetbrains.exposed:exposed-jdbc")
    implementation("org.jetbrains.exposed:exposed-java-time")
    implementation(platform("io.ktor:ktor-bom:3.6.2"))
    implementation("io.ktor:ktor-client-core")
    implementation("io.ktor:ktor-client-java")
    implementation("io.ktor:ktor-client-websockets")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("io.github.optimumcode:json-schema-validator:0.5.5")
    // Argon2id password hashing and backup key derivation (Bouncy Castle licence, MIT-style).
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    // The in-memory log buffer is a logback appender.
    implementation("ch.qos.logback:logback-classic:1.6.6")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val prepareRunnerFixture by tasks.registering(Exec::class) {
    workingDir(rootProject.projectDir)
    val command =
        listOf(
            "npm",
            "run",
            "build",
            "--workspace",
            "@manga-happiness/extractor-sdk",
            "--workspace",
            "@manga-happiness/source-runtime",
            "--workspace",
            "@manga-happiness/source-packages",
            "--workspace",
            "@manga-happiness/runtime-protocol",
            "--workspace",
            "@manga-happiness/extractor-runner",
        )
    commandLine(if (System.getProperty("os.name").startsWith("Windows")) listOf("cmd", "/d", "/c") + command else command)
    inputs.files(
        rootProject.fileTree("packages") {
            include("**/*.ts", "**/*.json", "**/*.mjs")
            exclude("**/node_modules/**", "**/dist/**")
        },
        rootProject.files("package.json", "package-lock.json", "tsconfig.base.json", "tsconfig.node.json"),
    )
    outputs.dirs(
        listOf("extractor-sdk", "source-runtime", "source-packages", "runtime-protocol", "extractor-runner").map {
            rootProject.file("packages/$it/dist")
        },
    )
    // Exec is not cacheable by default; the inputs above fully determine the compiled dist folders.
    outputs.cacheIf { true }
}

tasks.test {
    useJUnitPlatform { excludeTags("compose-heap") }
    dependsOn(prepareRunnerFixture)
    systemProperty("jdk.http.auth.tunneling.disabledSchemes", "")
    systemProperty("manga.project.root", rootProject.projectDir.absolutePath)
    systemProperty(
        "junit.jupiter.tempdir.deletion.strategy.default",
        "app.mangahappiness.infrastructure.storage.RetryingTempDirDeletion",
    )
}

/** Backup encryption under the Compose default heap (`-Xmx128m`), in its own JVM. */
val composeHeapTest by tasks.registering(Test::class) {
    group = "verification"
    description = "Runs the password backup round trip with the Compose default heap."
    testClassesDirs =
        sourceSets.test
            .get()
            .output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("compose-heap") }
    maxHeapSize = "128m"
    jvmArgs("-XX:+UseSerialGC")
    systemProperty(
        "junit.jupiter.tempdir.deletion.strategy.default",
        "app.mangahappiness.infrastructure.storage.RetryingTempDirDeletion",
    )
}

tasks.check { dependsOn(composeHeapTest) }
