package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.repository.RepositoryOffer
import app.mangahappiness.domain.models.source.repository.SourceRepository

interface SourceCatalogStore {
    fun repositories(): List<SourceRepository>

    fun repository(id: String): SourceRepository?

    fun registerRepository(repository: SourceRepository): SourceRepository

    fun updateRepositoryUrl(
        id: String,
        url: String,
        expectedRevision: Long,
    ): SourceRepository

    fun removeRepository(id: String)

    fun beginRefresh(
        id: String,
        now: Long,
    ): SourceRepository?

    fun completeRefresh(
        id: String,
        queryRevision: Long,
        sources: List<AvailableSource>,
        now: Long,
        name: String? = null,
    ): Boolean

    fun failRefresh(
        id: String,
        queryRevision: Long,
        errorCode: String,
        now: Long,
    ): Boolean

    fun offers(repositoryId: String? = null): List<RepositoryOffer>

    /** The offers of [sourceIds], from every repository. */
    fun offersOf(sourceIds: Collection<String>): List<RepositoryOffer>

    fun offer(id: String): RepositoryOffer?
}
