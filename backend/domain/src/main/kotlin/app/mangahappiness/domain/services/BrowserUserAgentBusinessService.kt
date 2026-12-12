package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.runner.RunnerVersion

/** The User-Agent strings Manga Happiness shares between its runner and challenge browsers. */
object BrowserUserAgentBusinessService {
    /**
     * The User-Agent used while neither a solver nor the image says which Chromium there is (development): a desktop
     * Chrome on Linux, the SDK's `DEFAULT_USER_AGENT`.
     */
    const val FALLBACK = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36"

    /**
     * The User-Agent a desktop Chrome on Linux sends for the Chromium build [chromium] (such as `159.0.8154.6`): Chrome
     * reports only the major version and a frozen platform, as the runner's `chromeUserAgent` does.
     */
    fun chrome(chromium: RunnerVersion): String? {
        val major =
            chromium.text
                .substringBefore('.')
                .toIntOrNull()
                ?.takeIf { it in 10..9999 } ?: return null
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
    }
}
