package app.mangahappiness.infrastructure.runtime.releases

import java.net.URI
import java.nio.file.Path

/**
 * Where runner releases come from and where the image keeps what verifies them. The origin is a
 * project constant ([repository] of the GitHub Releases API at [apiBase]), never a user setting;
 * an empty [repository] leaves releases unavailable.
 *
 * - [originHosts]: authorities (`host[:port]`) the release list and asset URLs may name.
 * - [assetHosts]: authorities a download may be redirected to; every hop is checked again.
 * - [publicKey]: Ed25519 key (SPKI PEM) of the image; without it updates are disabled.
 * - [engines]: the image's `runner-engines.json` (`node`, `chromium`, `playwright`, `impit`).
 * - [bundledManifest]: `runner-release.json` of the runner bundled in the image.
 * - [directory]: immutable release storage, one folder per archive SHA-256.
 * - [playwrightEntry]: module URL of the image's Playwright, given to a release's processes.
 * - [impitEntry]: module URL of the image's impit, the network client of sources, given likewise.
 * - [allowHttp]: plain HTTP for local test servers only.
 */
data class RunnerReleaseConfiguration(
    val repository: String,
    val directory: Path,
    val apiBase: URI = URI(GITHUB_API),
    val originHosts: Set<String> = GITHUB_ORIGIN_HOSTS,
    val assetHosts: Set<String> = GITHUB_ASSET_HOSTS,
    val publicKey: Path = Path.of("/opt/manga/runner-release/public-key.pem"),
    val engines: Path = Path.of("/opt/manga/runner-engines.json"),
    val bundledManifest: Path = Path.of("/opt/manga/runner/runner-release.json"),
    val playwrightEntry: String = "file:///opt/manga/node_modules/playwright/index.mjs",
    val impitEntry: String = "file:///opt/manga/node_modules/impit/index.wrapper.js",
    val allowHttp: Boolean = false,
) {
    init {
        require(repository.isEmpty() || REPOSITORY.matches(repository)) { "Invalid runner release repository" }
    }

    val configured: Boolean get() = repository.isNotEmpty()

    companion object {
        const val GITHUB_API = "https://api.github.com"
        val GITHUB_ORIGIN_HOSTS = setOf("api.github.com", "github.com")
        val GITHUB_ASSET_HOSTS = setOf("objects.githubusercontent.com", "release-assets.githubusercontent.com")
        private val REPOSITORY = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})/[A-Za-z0-9._-]{1,100}$")
    }
}
