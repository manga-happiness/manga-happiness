package app.mangahappiness.application

import app.mangahappiness.domain.models.source.repository.RepositoryOffer

/**
 * What the server import needs from source management: the offers of registered repositories and
 * the installation of one of them (through the ordinary installation service).
 */
interface MihonSourceInstaller {
    fun offers(): List<RepositoryOffer>

    /** Starts installing [offerId]; returns the source operation ID. */
    fun install(
        offerId: String,
        catalogRevision: Long,
        operationId: String,
    ): String
}
