package app.mangahappiness.infrastructure.mihon

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Real-backup evidence, separate from the fixtures: runs only when `MIHON_REAL_BACKUP` names a
 * local `.tachibk`, which is never committed. Prints only counts, never titles or credentials.
 */
class TachibkRealBackupTest {
    @Test
    fun `reads a real Komikku backup`() {
        val path = System.getenv("MIHON_REAL_BACKUP")?.let(Path::of)
        assumeTrue(path != null && Files.isRegularFile(path))
        val backup = Files.newInputStream(path!!).use { TachibkCodec().read(it, 512L * 1024 * 1024) }
        val bySource = backup.works.groupingBy { it.source }.eachCount()

        println("works=${backup.works.size} categories=${backup.categories.size} sources=${backup.sources.size}")
        println("mangaflix=${bySource[6813136769153267900]} toonlivre=${bySource[2834885536325274328]}")
        println("chapters=${backup.works.sumOf { it.chapters.size }} tracking=${backup.works.sumOf { it.tracking.size }}")
        println("tokens=${backup.trackerTokens} ignored=${backup.ignored}")
        assertTrue(backup.works.isNotEmpty())
    }
}
