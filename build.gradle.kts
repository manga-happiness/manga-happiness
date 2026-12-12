import org.gradle.api.tasks.bundling.Jar
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import org.jlleitschuh.gradle.ktlint.KtlintExtension

plugins {
    base
    id("org.jlleitschuh.gradle.ktlint") version "14.2.0"
    kotlin("jvm") version "2.4.21" apply false
    kotlin("plugin.serialization") version "2.4.21" apply false
}

configure<KtlintExtension> {
    version.set("1.8.0")
    filter {
        exclude("**/.build/**", "**/build/**", "**/.gradle/**", "**/node_modules/**")
    }
}

allprojects {
    group = "app.mangahappiness"
    version = "1.0.0"
}

subprojects {
    apply(plugin = "org.jetbrains.kotlin.jvm")
    apply(plugin = "org.jlleitschuh.gradle.ktlint")

    extensions.configure<KtlintExtension> {
        version.set("1.8.0")
        filter {
            exclude("**/build/**", "**/.gradle/**")
        }
    }

    extensions.configure<KotlinJvmProjectExtension> {
        jvmToolchain(25)
        compilerOptions {
            allWarningsAsErrors.set(true)
        }
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        jvmArgs("--enable-native-access=ALL-UNNAMED")
        // Half the processors: one fork on the 2-core CI runners, where module test tasks already run in parallel.
        maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
    }

    tasks.withType<Jar>().configureEach {
        from(rootProject.file("LICENSE")) { into("META-INF") }
        from(rootProject.file("THIRD_PARTY_NOTICES.md")) { into("META-INF") }
        from(rootProject.file("LICENSES")) { into("META-INF/LICENSES") }
    }

    tasks.register("toolchains") {
        doLast {
            check(JavaVersion.current() == JavaVersion.VERSION_25) { "Run Gradle with Java 25" }
            println("${project.path}: Java ${JavaVersion.current()}, Kotlin 2.4.21")
        }
    }
}

tasks.named("check") { dependsOn(subprojects.map { "${it.path}:check" }) }
tasks.named("build") { dependsOn(subprojects.map { "${it.path}:build" }) }

tasks.named("ktlintCheck") { dependsOn(subprojects.map { "${it.path}:ktlintCheck" }) }
tasks.named("ktlintFormat") { dependsOn(subprojects.map { "${it.path}:ktlintFormat" }) }

apply(from = "gradle/architecture.gradle.kts")
