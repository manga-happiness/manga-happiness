plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

dependencies {
    implementation(project(":backend:domain"))
    implementation(project(":backend:application"))
    implementation(project(":backend:infrastructure"))
    // Swagger UI page of the reading API contract (Apache-2.0), served from its webjar.
    implementation("org.webjars:swagger-ui:5.25.3")
    implementation(platform("io.ktor:ktor-bom:3.6.2"))
    implementation("io.ktor:ktor-server-core")
    implementation("io.ktor:ktor-server-cio")
    implementation("io.ktor:ktor-server-websockets")
    implementation("io.ktor:ktor-server-status-pages")
    implementation("io.ktor:ktor-server-config-yaml")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.slf4j:slf4j-api:2.0.20")
    runtimeOnly("ch.qos.logback:logback-classic:1.6.6")
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("io.ktor:ktor-client-core")
    testImplementation("io.ktor:ktor-client-java")
    testImplementation("io.ktor:ktor-client-websockets")
    testImplementation("org.flywaydb:flyway-core:12.11.0")
    testImplementation("com.zaxxer:HikariCP:7.1.0")
    testImplementation("io.github.optimumcode:json-schema-validator:0.5.5")
    // The startup banner test raises logger levels the test configuration keeps at ERROR.
    testImplementation("ch.qos.logback:logback-classic:1.6.6")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val mainClassName = "app.mangahappiness.server.ServerApplicationKt"

tasks.jar {
    // A fixed name, so the image, Compose files and tests never repeat the version.
    archiveFileName.set("server.jar")
    manifest.attributes(
        "Main-Class" to mainClassName,
        "Enable-Native-Access" to "ALL-UNNAMED",
        "Class-Path" to provider { configurations.runtimeClasspath.get().joinToString(" ") { "lib/${it.name}" } },
    )
}

/** The runnable backend: `server.jar` next to the `lib/` folder its manifest names. */
val executable by tasks.registering(Sync::class) {
    group = "distribution"
    description = "Assembles the executable backend jar with its libraries in build/executable."
    from(tasks.jar)
    into(layout.buildDirectory.dir("executable"))
    into("lib") { from(configurations.runtimeClasspath) }
}

tasks.assemble { dependsOn(executable) }

// Runs the backend from the build, as `java -jar` would.
tasks.register<JavaExec>("run") {
    group = "application"
    description = "Runs the backend with the configuration from the environment."
    mainClass.set(mainClassName)
    classpath = sourceSets.main.get().runtimeClasspath
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    workingDir = rootProject.projectDir
}

tasks.test {
    dependsOn(":backend:infrastructure:prepareRunnerFixture")
    systemProperty("manga.project.root", rootProject.projectDir.absolutePath)
    // Windows keeps just-deleted files "delete pending" for a moment; the strategy retries instead of failing the test.
    systemProperty(
        "junit.jupiter.tempdir.deletion.strategy.default",
        "app.mangahappiness.server.testing.RetryingTempDirDeletion",
    )
    System.getProperty("manga.characterization.record")?.let { systemProperty("manga.characterization.record", it) }
}
