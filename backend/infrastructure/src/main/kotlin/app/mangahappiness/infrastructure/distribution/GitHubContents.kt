package app.mangahappiness.infrastructure.distribution

import java.util.Locale

private val githubContents = Regex("^/repos/([^/]+/[^/]+)/contents/", RegexOption.IGNORE_CASE)

internal fun githubContentsRepository(url: DistributionUrl): String? =
    if (url.scheme == "https" && url.host == "api.github.com" && url.port == 443) {
        githubContents
            .find(url.encodedPath)
            ?.groupValues
            ?.get(1)
            ?.lowercase(Locale.ROOT)
    } else {
        null
    }
