package app.mangahappiness.server.composition

import app.mangahappiness.application.ports.ImageEngine
import app.mangahappiness.infrastructure.images.VipsCommand
import app.mangahappiness.infrastructure.images.VipsImageEngine
import java.nio.file.Path

/**
 * The image engine of the composition and its startup check. Production always builds [vips]: the
 * `vips` and `vipsheader` of the image, or the development-only `MANGA_VIPS_COMMAND` prefix, read
 * from the environment and never from the configuration, the API or the database. Only tests replace
 * it (through [MangaServer.start]), with a double that has no libvips to check.
 */
internal class ImageEngineSetup(
    val engine: ImageEngine,
    val verify: () -> Unit,
    /**
     * The only folder the engine can read and write in, when it cannot reach every one: the download
     * directory, the only folder the development command's container mounts. Null in production.
     */
    val reach: Path? = null,
) {
    companion object {
        /** The libvips engine over [command], working under [downloadDirectory]. */
        fun vips(
            downloadDirectory: Path,
            command: VipsCommand = command(),
        ): ImageEngineSetup =
            VipsImageEngine(command, downloadDirectory).let {
                ImageEngineSetup(it, it::verify, downloadDirectory.takeIf { command.prefix.isNotEmpty() })
            }

        /** The libvips command: no prefix, or the one in `MANGA_VIPS_COMMAND` of [environment] split into arguments. */
        fun command(environment: Map<String, String> = System.getenv()): VipsCommand =
            VipsCommand.of(environment[VipsCommand.ENVIRONMENT_VARIABLE])
    }
}
