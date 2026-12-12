package app.mangahappiness.infrastructure.distribution

import app.mangahappiness.application.DistributionFailure

/**
 * Offers of one multi-source package point at the same archive. Every offer sharing a package URL or hash
 * must declare the same archive, source version and entrypoint.
 */
internal class SharedPackages {
    data class Declaration(
        val packageVersion: Long,
        val url: String,
        val bytes: Long,
        val sha256: String,
        val version: String,
        val entrypoint: String,
    )

    private val byUrl = mutableMapOf<String, Declaration>()
    private val byHash = mutableMapOf<String, Declaration>()

    fun add(declaration: Declaration) {
        for ((groups, key) in listOf(byUrl to declaration.url, byHash to declaration.sha256)) {
            val first = groups.putIfAbsent(key, declaration) ?: continue
            if (first != declaration) {
                throw DistributionFailure("INVALID_SOURCE_INDEX", "Offers sharing a package must declare the same multi-source archive")
            }
        }
    }
}
