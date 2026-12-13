package app.mangahappiness.server.composition.modules

import app.mangahappiness.infrastructure.runtime.releases.RunnerReleaseConfiguration
import app.mangahappiness.server.composition.ServerSettings
import java.net.URI
import java.nio.file.Path

/**
 * The runner release origin and image files from `application.yaml` (`manga.runner-releases.*`).
 * These are build constants with no environment variable: the origin is the project's, never a
 * user setting, and tests override them with properties.
 */
object RunnerReleaseSettings {
    fun configuration(
        settings: ServerSettings,
        businessDirectory: Path,
    ): RunnerReleaseConfiguration {
        val defaults = RunnerReleaseConfiguration("", Path.of(""))
        return RunnerReleaseConfiguration(
            repository = settings.string("manga.runner-releases.repository", ""),
            directory = businessDirectory.toAbsolutePath().resolve("runner").resolve("releases"),
            apiBase = URI(settings.string("manga.runner-releases.api-base", RunnerReleaseConfiguration.GITHUB_API)),
            originHosts = settings.list("manga.runner-releases.origin-hosts", defaults.originHosts.toList()).toSet(),
            assetHosts = settings.list("manga.runner-releases.asset-hosts", defaults.assetHosts.toList()).toSet(),
            publicKey = Path.of(settings.string("manga.runner-releases.public-key", defaults.publicKey.toString())),
            engines = Path.of(settings.string("manga.runner-releases.engines", defaults.engines.toString())),
            bundledManifest = Path.of(settings.string("manga.runner-releases.bundled-manifest", defaults.bundledManifest.toString())),
            playwrightEntry = settings.string("manga.runner-releases.playwright-entry", defaults.playwrightEntry),
            impitEntry = settings.string("manga.runner-releases.impit-entry", defaults.impitEntry),
            allowHttp = settings.boolean("manga.runner-releases.allow-http", false),
        )
    }
}
