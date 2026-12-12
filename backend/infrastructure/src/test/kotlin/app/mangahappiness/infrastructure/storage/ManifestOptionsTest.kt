package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class ManifestOptionsTest {
    @Test
    fun `the options object keeps the field names and order of the output options`() {
        assertEquals(
            """{"saveAsCbz":true,"splitTallImages":false,"splitTargetHeightPx":1800}""",
            JsonValues.print(ManifestOptions.element(OutputOptions(saveAsCbz = true, splitTallImages = false, splitTargetHeightPx = 1800))),
        )
    }

    @Test
    fun `changing the format changes only options saveAsCbz and keeps every other byte`() {
        for (cbz in listOf(false, true)) {
            val original = manifest(cbz)
            val changed = ManifestOptions.withSaveAsCbz(parse(original), !cbz)
            assertEquals(
                original.replace("\"saveAsCbz\":$cbz", "\"saveAsCbz\":${!cbz}"),
                String(ChapterOutputFiles.bytes(changed), Charsets.UTF_8),
            )
            // Setting the same format again gives back the same bytes.
            assertEquals(original, String(ChapterOutputFiles.bytes(ManifestOptions.withSaveAsCbz(parse(original), cbz)), Charsets.UTF_8))
        }
    }

    @Test
    fun `a manifest without a saveAsCbz flag in its options is refused`() {
        for (manifest in listOf("""{"version":1}""", """{"options":[]}""", """{"options":{"saveAsCbz":"true"}}""", """{"options":{}}""")) {
            val failure = assertThrows(FileFailure::class.java) { ManifestOptions.withSaveAsCbz(parse(manifest), true) }
            assertEquals("INVALID_OUTPUT_MANIFEST", failure.code, manifest)
        }
    }

    private fun parse(text: String) = JsonValues.parse(text) as JsonObject

    /** A promoted manifest as the processor writes it (fields in order, `saveAsCbz` not first in the object). */
    private fun manifest(cbz: Boolean) =
        """{"version":1,"downloadId":"job-1",""" +
            """"chapter":{"sourceId":"source","mangaId":"manga","chapterId":"chapter","number":"1"},""" +
            """"sourcePageCount":1,"outputFileCount":1,""" +
            """"options":{"saveAsCbz":$cbz,"splitTallImages":true,"splitTargetHeightPx":50},""" +
            """"sourceChecksums":["${"a".repeat(64)}"],""" +
            """"files":[{"page":0,"part":0,"name":"000001__000001.jpg","bytes":17,"checksum":"${"b".repeat(64)}"}],""" +
            """"metadata":[],"warnings":["saveAsCbz is only an option name here"]}"""
}
