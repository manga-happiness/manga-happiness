package app.mangahappiness.infrastructure.runtime.process

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class RunnerLaunchTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `a development command is parsed from a line or a JSON array`() {
        assertEquals(listOf("node", "packages/x/main.js"), RunnerLaunch.of("node  packages/x/main.js").command)
        assertEquals(listOf("docker", "run", "-i"), RunnerLaunch.of("""["docker","run","-i"]""").command)
        assertTrue(RunnerLaunch.of("node main.js").development)
        assertFalse(RunnerLaunch.of(" ").development)
    }

    @Test
    fun `a relative file of the backend directory becomes absolute because the runner starts elsewhere`() {
        val entry = directory.resolve("packages/x/main.js")
        Files.createDirectories(entry.parent)
        Files.createFile(entry)

        val launch = RunnerLaunch.of("node packages/x/main.js --flag", directory)

        assertEquals(listOf("node", entry.normalize().toString(), "--flag"), launch.command)
    }

    @Test
    fun `only an absent image launcher is reported as missing`() {
        assertFalse(RunnerLaunch.of("node main.js").missingLauncher())
        assertTrue(RunnerLaunch(listOf(directory.resolve("absent-launcher").toString(), "node"), development = false).missingLauncher())
        val present = Files.createFile(directory.resolve("launcher"))
        assertFalse(RunnerLaunch(listOf(present.toString(), "node"), development = false).missingLauncher())
    }
}
