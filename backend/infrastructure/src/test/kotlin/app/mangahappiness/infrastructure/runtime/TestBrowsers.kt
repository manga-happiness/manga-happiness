package app.mangahappiness.infrastructure.runtime

import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/** What the machine running the tests offers the solver processes. */
internal object TestBrowsers {
    /** Mirrors the runner's own check (`remote-display-available.ts`), with the PATH it inherits. */
    fun remoteDisplayAvailable(): Boolean {
        if (!System.getProperty("os.name").lowercase().startsWith("linux")) return false
        val folders =
            System
                .getenv("PATH")
                .orEmpty()
                .split(File.pathSeparator)
                .filter(String::isNotBlank)
        return listOf("Xvfb", "x11vnc").all { program -> folders.any { Files.isExecutable(Path.of(it, program)) } }
    }

    /**
     * Where the test machine's Playwright keeps Chromium. The solver gets the runtime directory as
     * its HOME, so Playwright's default cache under the real home must be named explicitly.
     */
    fun path(): String {
        System.getenv("PLAYWRIGHT_BROWSERS_PATH")?.takeIf(String::isNotBlank)?.let { return it }
        val home = Path.of(System.getProperty("user.home"))
        val os = System.getProperty("os.name").lowercase()
        return when {
            os.startsWith("windows") -> Path.of(System.getenv("LOCALAPPDATA") ?: home.resolve("AppData/Local").toString())
            os.startsWith("mac") -> home.resolve("Library/Caches")
            else -> System.getenv("XDG_CACHE_HOME")?.takeIf(String::isNotBlank)?.let(Path::of) ?: home.resolve(".cache")
        }.resolve("ms-playwright").toString()
    }
}
