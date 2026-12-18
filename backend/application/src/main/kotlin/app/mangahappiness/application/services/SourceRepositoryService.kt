package app.mangahappiness.application.services

import app.mangahappiness.application.DistributionFailure
import app.mangahappiness.application.RepositoryAuthentication
import app.mangahappiness.application.RepositoryHeader
import app.mangahappiness.application.RepositoryTestFailure
import app.mangahappiness.application.SourceManagementChanges
import app.mangahappiness.application.SourceManagementFailure
import app.mangahappiness.application.SourceRepositoryDistribution
import app.mangahappiness.application.stores.RepositoryHeaderStore
import app.mangahappiness.application.stores.SourceCatalogStore
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceCodeVersion
import app.mangahappiness.domain.models.source.repository.RepositoryOffer
import app.mangahappiness.domain.models.source.repository.SourceRepository
import app.mangahappiness.domain.services.SourceLifecycleBusinessService
import java.util.UUID

/** Repository configuration never installs sources or acquires a manga session. */
class SourceRepositoryService(
    private val catalog: SourceCatalogStore,
    private val distribution: SourceRepositoryDistribution,
    private val credentials: RepositoryHeaderStore,
    private val installedVersion: (String) -> String? = { null },
    private val now: () -> Long = System::currentTimeMillis,
    private val nextId: () -> String = { UUID.randomUUID().toString() },
    private val changes: SourceManagementChanges = SourceManagementChanges {},
    private val activeSdk: () -> String? = { null },
) {
    fun test(
        url: String,
        headers: List<RepositoryHeader> = emptyList(),
    ): Int =
        try {
            distribution
                .index(url, headers)
                .catalog.sources.size
        } catch (failure: DistributionFailure) {
            val diagnostic =
                when (failure.code) {
                    "HTTP_ERROR" -> {
                        when (failure.httpStatus) {
                            401 -> {
                                "REPOSITORY_AUTHENTICATION_REQUIRED" to
                                    "The repository rejected authentication. Check the authentication headers."
                            }

                            403 -> {
                                "REPOSITORY_ACCESS_DENIED" to
                                    "The repository denied access. Check credential permissions and access limits."
                            }

                            404 -> {
                                "REPOSITORY_INDEX_NOT_FOUND" to
                                    "The repository index was not found or is private. Check the JSON URL and credential permissions."
                            }

                            429 -> {
                                "REPOSITORY_RATE_LIMITED" to "The repository rate limit was reached. Wait before testing again."
                            }

                            else -> {
                                "REPOSITORY_UNREACHABLE" to
                                    "Cannot access the repository index. Check its URL or try again later."
                            }
                        }
                    }

                    "INVALID_ARGUMENT" -> {
                        "INVALID_REPOSITORY_CONFIGURATION" to
                            "The repository URL or headers are invalid. Check the index URL and header names and values."
                    }

                    "INVALID_SOURCE_INDEX", "INVALID_SOURCE_MANIFEST", "INVALID_SOURCE_PACKAGE", "INVALID_RESPONSE" -> {
                        "INVALID_REPOSITORY_INDEX" to
                            "The URL did not return a valid repository JSON index."
                    }

                    "INCOMPATIBLE_SOURCE_CONTRACT" -> {
                        "INCOMPATIBLE_REPOSITORY_INDEX" to
                            "The repository index format is not supported by this application."
                    }

                    "CANCELLED" -> {
                        "REPOSITORY_TEST_TIMEOUT" to "The repository did not respond within the test deadline. Try again later."
                    }

                    else -> {
                        null
                    }
                } ?: throw failure
            throw RepositoryTestFailure(diagnostic.first, diagnostic.second, failure.httpStatus)
        }

    fun repositories(): List<SourceRepository> = catalog.repositories()

    /**
     * The sources an index offers now, read without registering it or changing anything (a restore
     * shows the versions before the administrator confirms an installation). Failures are
     * [DistributionFailure].
     */
    fun preview(
        url: String,
        headers: List<RepositoryHeader>,
    ): List<AvailableSource> {
        val sdk = activeSdk()
        return distribution
            .index(url, distribution.validateHeaders(headers))
            .catalog.sources
            .map { withCompatibility(it, sdk) }
    }

    fun offers(repositoryId: String? = null): List<RepositoryOffer> {
        if (repositoryId != null) repository(repositoryId)
        val sdk = activeSdk()
        return catalog.offers(repositoryId).map { offer -> offer.copy(source = withCompatibility(offer.source, sdk)) }
    }

    /** The offers of [sourceIds] only, as [offers] gives them, without reading the rest of the catalog. */
    fun offersOf(sourceIds: Collection<String>): List<RepositoryOffer> {
        val sdk = activeSdk()
        return catalog.offersOf(sourceIds).map { offer -> offer.copy(source = withCompatibility(offer.source, sdk)) }
    }

    private fun withCompatibility(
        source: AvailableSource,
        sdk: String?,
    ): AvailableSource {
        val error = SourceLifecycleBusinessService.compatibilityError(source, sdk)
        return if (error == null) source else source.copy(compatible = false, compatibilityError = error)
    }

    @Synchronized
    fun register(
        url: String,
        headers: List<RepositoryHeader>? = null,
    ): SourceRepository {
        val normalized = distribution.normalizeIndexUrl(url)
        val exists = catalog.repositories().any { it.url == normalized }
        val validated = headers?.let(distribution::validateHeaders) ?: emptyList<RepositoryHeader>().takeUnless { exists }
        val previous = validated?.let { credentials.headers(normalized) }
        if (validated != null) credentials.replace(normalized, validated)
        val registered =
            try {
                catalog.registerRepository(SourceRepository(nextId(), normalized, now()))
            } catch (failure: Exception) {
                if (previous != null) credentials.replace(normalized, previous)
                throw failure
            }
        changes.changed()
        return registered
    }

    fun authentication(id: String): RepositoryAuthentication =
        try {
            val names = headers(id).map(RepositoryHeader::name)
            RepositoryAuthentication(if (names.isEmpty()) "NONE" else "HEADERS", names)
        } catch (_: DistributionFailure) {
            RepositoryAuthentication("UNAVAILABLE")
        }

    fun headers(id: String): List<RepositoryHeader> = credentials.headers(repository(id).url)

    fun document(id: String): String {
        val url = repository(id).url
        return distribution.index(url, credentials.headers(url)).json
    }

    @Synchronized
    fun setAuthentication(
        id: String,
        headers: List<RepositoryHeader>?,
    ): SourceRepository {
        val repository = repository(id)
        credentials.replace(repository.url, distribution.validateHeaders(headers.orEmpty()))
        changes.changed()
        return repository
    }

    @Synchronized
    fun remove(id: String) {
        val repository = repository(id)
        val previous = credentials.headers(repository.url)
        credentials.replace(repository.url, emptyList())
        try {
            catalog.removeRepository(id)
        } catch (failure: Exception) {
            credentials.replace(repository.url, previous)
            throw failure
        }
        changes.changed()
    }

    @Synchronized
    fun update(
        id: String,
        url: String,
        headers: List<RepositoryHeader>,
        expectedRevision: Long,
    ): SourceRepository {
        val existing = repository(id)
        if (existing.revision != expectedRevision) throw SourceManagementFailure("STALE_REPOSITORY")
        val normalized = distribution.normalizeIndexUrl(url)
        if (catalog.repositories().any { it.id != id && it.url == normalized }) {
            throw SourceManagementFailure("REPOSITORY_URL_CONFLICT")
        }
        val previousHeaders = credentials.headers(normalized)
        credentials.replace(normalized, distribution.validateHeaders(headers))
        val updated =
            try {
                catalog.updateRepositoryUrl(id, normalized, expectedRevision)
            } catch (failure: Exception) {
                credentials.replace(normalized, previousHeaders)
                throw failure
            }
        try {
            if (normalized != existing.url) credentials.replace(existing.url, emptyList())
        } finally {
            changes.changed()
        }
        return updated
    }

    fun refresh(id: String): SourceRepository {
        val query = catalog.beginRefresh(id, now()) ?: throw SourceManagementFailure("REPOSITORY_NOT_FOUND")
        changes.changed()
        try {
            val index = distribution.index(query.url, credentials.headers(query.url)).catalog
            val offers =
                index.sources.map { source ->
                    val installed = installedVersion(source.descriptor.id)
                    source.copy(newerThanInstalled = installed != null && SourceCodeVersion.isNewer(source.descriptor.version, installed))
                }
            catalog.completeRefresh(id, query.queryRevision, offers, now(), index.name)
        } catch (failure: DistributionFailure) {
            catalog.failRefresh(id, query.queryRevision, failure.code, now())
        } finally {
            changes.changed()
        }
        // A later refresh may already have won; never return its predecessor as current.
        return repository(id)
    }

    /**
     * Reads every registered index again, one after another. A failing index keeps its last valid
     * catalog and reports its error code; a repository removed meanwhile is left out.
     */
    fun refreshAll(): List<SourceRepository> =
        catalog.repositories().mapNotNull { repository ->
            try {
                refresh(repository.id)
            } catch (failure: SourceManagementFailure) {
                if (failure.code != "REPOSITORY_NOT_FOUND") throw failure
                null
            }
        }

    private fun repository(id: String): SourceRepository = catalog.repository(id) ?: throw SourceManagementFailure("REPOSITORY_NOT_FOUND")
}
