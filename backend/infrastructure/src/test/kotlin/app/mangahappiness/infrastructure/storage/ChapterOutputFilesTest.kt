package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ChapterOutputFilesTest {
    @TempDir lateinit var directory: Path

    private val files by lazy { ChapterOutputFiles(directory) }

    @Test
    fun `the place of an output is the chapter folder or the same name with cbz`() {
        val folder = directory.resolve("library/manga-Title-0a1b2c3d/chapter-Chapter 1-job-1")
        assertEquals(folder, ChapterOutputFiles.place(folder, cbz = false))
        assertEquals(folder.resolveSibling("chapter-Chapter 1-job-1.cbz"), ChapterOutputFiles.place(folder, cbz = true))
    }

    @Test
    fun `the counterpart of a folder is the same name with cbz`() {
        assertEquals(
            "library/manga-Title-0a1b2c3d/chapter-Chapter 1-job-1.cbz",
            files.counterpart("library/manga-Title-0a1b2c3d/chapter-Chapter 1-job-1", "job-1", cbz = false),
        )
    }

    @Test
    fun `the counterpart of a CBZ is the same name without cbz`() {
        assertEquals(
            "library/manga-Title-0a1b2c3d/chapter-Chapter 1-job-1",
            files.counterpart("library/manga-Title-0a1b2c3d/chapter-Chapter 1-job-1.cbz", "job-1", cbz = true),
        )
    }

    @Test
    fun `a path outside the output layout has no counterpart`() {
        val refused =
            listOf(
                // Another chapter's id, or the wrong format for the path.
                Triple("library/manga-Title-0a1b2c3d/chapter-Chapter 1-job-2", "job-1", false),
                Triple("library/manga-Title-0a1b2c3d/chapter-Chapter 1-job-1.cbz", "job-1", false),
                Triple("library/manga-Title-0a1b2c3d/chapter-Chapter 1-job-1", "job-1", true),
                // Outside library/manga-…/chapter-…, or a way out of the root.
                Triple("library/other/chapter-Chapter 1-job-1", "job-1", false),
                Triple("downloads/manga-Title-0a1b2c3d/chapter-Chapter 1-job-1", "job-1", false),
                Triple("library/manga-Title-0a1b2c3d/extra/chapter-Chapter 1-job-1", "job-1", false),
                Triple("library/manga-Title-0a1b2c3d/../chapter-Chapter 1-job-1", "job-1", false),
                Triple("library/manga-Title\\..\\x/chapter-Chapter 1-job-1", "job-1", false),
            )
        for ((path, id, cbz) in refused) {
            val failure = assertThrows(FileFailure::class.java, { files.counterpart(path, id, cbz) }, path)
            assertEquals("INVALID_OUTPUT_PATH", failure.code, path)
        }
    }
}
