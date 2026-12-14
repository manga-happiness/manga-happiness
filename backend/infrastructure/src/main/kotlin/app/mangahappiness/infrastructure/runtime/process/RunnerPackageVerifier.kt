package app.mangahappiness.infrastructure.runtime.process

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.domain.services.SourceLifecycleBusinessService
import app.mangahappiness.infrastructure.runtime.channel.ProcessLogWriter
import app.mangahappiness.infrastructure.runtime.channel.ProcessRole
import app.mangahappiness.infrastructure.runtime.channel.ProcessStderrDrain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * Verifies a stored revision before its activation in a disposable runner process (the same launch
 * command, through the launcher in production): `verify-package` loads the revision from the
 * read-only package root, checks its declaration, exports and manifest, prints one JSON line and
 * exits. The long-lived runner therefore never loads a rejected revision. The manifest travels on
 * the child's stdin (`--manifest -`), so a development runner in `docker run -i` needs no host file.
 */
class RunnerPackageVerifier(
    /** The runner the next start would use, so a revision is verified by the runner that will load it. */
    private val launches: RunnerLaunchSource,
    private val launcher: RunnerProcessLauncher,
    private val packagesRoot: Path,
    private val runtimeDirectory: Path,
    private val timeout: Duration = DEFAULT_TIMEOUT,
    private val host: Map<String, String> = System.getenv(),
) {
    /** Runs the verification; fails with the retryable `RUNTIME_UNAVAILABLE` when no answer arrives. */
    fun verify(
        hash: String,
        packageVersion: Long,
        manifest: JsonObject,
    ): RunnerVerification {
        require(HASH.matches(hash)) { "Invalid package hash" }
        val start = launches.next()
        val launch = start.launch
        val minimumSdk = (manifest["minimumSdk"] as? JsonPrimitive)?.content
        if (minimumSdk != null &&
            launch.bundledSdkVersion()?.let { !SourceLifecycleBusinessService.supportsSdk(minimumSdk, it) } == true
        ) {
            return RunnerVerification.Rejected(SourceLifecycleBusinessService.SOURCE_NEEDS_NEWER_APP)
        }
        val process =
            try {
                Files.createDirectories(runtimeDirectory)
                launcher.start(
                    launch.with(
                        listOf(
                            "verify-package",
                            "--packages-root",
                            packagesRoot.toAbsolutePath().normalize().toString(),
                            "--hash",
                            hash,
                            "--manifest",
                            "-",
                            "--package-version",
                            packageVersion.toString(),
                        ),
                    ),
                    RunnerEnvironment.build(runtimeDirectory, launch.development, host, start = start.environment),
                    runtimeDirectory,
                )
            } catch (_: IOException) {
                throw SourceFailure(UNAVAILABLE, true)
            }
        Thread
            .ofPlatform()
            .daemon(true)
            .name("runner-verify-stderr")
            .start(ProcessStderrDrain(process.stderr, ProcessLogWriter.of(ProcessRole.RUNNER, "runner-verify"))::run)
        val output = ByteArrayOutputStream()
        val reader =
            Thread.ofPlatform().daemon(true).name("runner-verify-stdout").start {
                runCatching {
                    process.stdout.use { input ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            synchronized(output) { if (output.size() < MAX_OUTPUT) output.write(buffer, 0, count) }
                        }
                    }
                }
            }
        // The manifest goes to stdin, which is then closed; a process that already exited makes this fail harmlessly.
        runCatching {
            process.stdin.use { it.write(Json.encodeToString(JsonObject.serializer(), manifest).encodeToByteArray()) }
        }
        if (!process.waitFor(timeout)) {
            process.destroyForcibly()
            logger.warn("Package verification timed out")
            throw SourceFailure(UNAVAILABLE, true)
        }
        reader.join(Duration.ofSeconds(5))
        if (RunnerIsolation.refused(process)) throw SourceFailure(RunnerIsolation.CODE, true)
        val text = synchronized(output) { output.toByteArray().decodeToString() }
        return parse(text)
    }

    private fun parse(text: String): RunnerVerification {
        val line = text.lineSequence().map(String::trim).lastOrNull(String::isNotEmpty) ?: throw SourceFailure(UNAVAILABLE, true)
        val result = runCatching { Json.parseToJsonElement(line) as JsonObject }.getOrNull() ?: throw SourceFailure(CONTRACT_VIOLATION)
        val ok = (result["ok"] as? JsonPrimitive)?.booleanOrNull ?: throw SourceFailure(CONTRACT_VIOLATION)
        if (!ok) {
            val code = ((result["error"] as? JsonObject)?.get("code") as? JsonPrimitive)?.content
            return RunnerVerification.Rejected(code?.takeIf(CODE::matches) ?: "SOURCE_PREPARATION_FAILED")
        }
        val outer = result["source"] as? JsonObject ?: throw SourceFailure(CONTRACT_VIOLATION)
        // `verify-package` prints the `load-revision` reply: {sourceId, revision, source}.
        return RunnerVerification.Verified(outer["source"] as? JsonObject ?: outer)
    }

    companion object {
        val DEFAULT_TIMEOUT: Duration = Duration.ofSeconds(60)
        private const val UNAVAILABLE = "RUNTIME_UNAVAILABLE"
        private const val CONTRACT_VIOLATION = "RUNNER_CONTRACT_VIOLATION"
        private const val MAX_OUTPUT = 64 * 1024
        private val HASH = Regex("[a-f0-9]{64}")
        private val CODE = Regex("[A-Z][A-Z0-9_]{0,127}")
        private val logger = LoggerFactory.getLogger(RunnerPackageVerifier::class.java)
    }
}
