package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.TrackerCredentials
import app.mangahappiness.application.stores.MihonImportStore
import app.mangahappiness.domain.models.mihon.MihonCredential
import app.mangahappiness.domain.models.mihon.MihonCredentialState
import app.mangahappiness.domain.models.mihon.MihonCustomization
import app.mangahappiness.domain.models.mihon.MihonImportKind
import app.mangahappiness.domain.models.mihon.MihonImportSession
import app.mangahappiness.domain.models.mihon.MihonImportState
import app.mangahappiness.domain.models.mihon.MihonImportWork
import app.mangahappiness.domain.models.mihon.MihonLinkState
import app.mangahappiness.domain.models.mihon.MihonPendingReason
import app.mangahappiness.domain.models.mihon.MihonSourceOffer
import app.mangahappiness.domain.models.mihon.MihonSourceResolution
import app.mangahappiness.domain.models.mihon.MihonSourceState
import app.mangahappiness.domain.models.mihon.MihonTarget
import app.mangahappiness.domain.models.mihon.MihonWorkChapter
import app.mangahappiness.domain.models.mihon.MihonWorkLink
import app.mangahappiness.domain.models.mihon.MihonWorkResult
import app.mangahappiness.domain.models.mihon.MihonWorkState
import app.mangahappiness.infrastructure.security.SecretCipher
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.MihonImportCredentialsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.MihonImportSessionsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.MihonImportWorksTable
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/**
 * Mihon import sessions, works and file credentials, each method one short transaction. Session
 * data without its own columns is kept as JSON; credentials are encrypted and bound to their
 * session and provider, and go away with the session.
 */
internal class MihonImportPersistenceAdapter(
    private val db: BusinessDatabase,
    private val cipher: SecretCipher,
) : MihonImportStore {
    override fun create(
        session: MihonImportSession,
        works: List<MihonImportWork>,
        credentials: Map<String, TrackerCredentials>,
    ) = db.write {
        check(sessionRow(session.id) == null) { "Mihon import session already exists" }
        MihonImportSessionsTable.insert {
            it[publicId] = session.id
            it[ownerId] = session.owner
            it[kind] = session.kind.name
            it[createdAt] = session.createdAt
            writeSession(it, session, session.revision)
        }
        MihonImportWorksTable.batchInsert(works, shouldReturnGeneratedValues = false) { work ->
            this[MihonImportWorksTable.sessionId] = session.id
            this[MihonImportWorksTable.position] = work.key
            writeWork(this, work)
        }
        credentials.forEach { (provider, value) ->
            MihonImportCredentialsTable.insert {
                it[sessionId] = session.id
                it[MihonImportCredentialsTable.provider] = provider
                it[state] = MihonCredentialState.FOUND.name
                it[accessToken] = cipher.encrypt(value.accessToken, context(session.id, provider, "access"))
                it[refreshToken] = value.refreshToken?.let { token -> cipher.encrypt(token, context(session.id, provider, "refresh")) }
                it[expiresAt] = value.expiresAt
            }
        }
        Unit
    }

    override fun session(id: String): MihonImportSession? = db.read { sessionRow(id)?.let(::session) }

    override fun latest(
        owner: String,
        kind: MihonImportKind,
    ): MihonImportSession? =
        db.read {
            MihonImportSessionsTable
                .selectAll()
                .where { (MihonImportSessionsTable.ownerId eq owner) and (MihonImportSessionsTable.kind eq kind.name) }
                .orderBy(MihonImportSessionsTable.createdAt to SortOrder.DESC, MihonImportSessionsTable.id to SortOrder.DESC)
                .limit(1)
                .singleOrNull()
                ?.let(::session)
        }

    override fun open(): List<MihonImportSession> =
        db.read {
            MihonImportSessionsTable
                .selectAll()
                .where { MihonImportSessionsTable.state inList MihonImportState.entries.filter { it.open }.map { it.name } }
                .orderBy(MihonImportSessionsTable.createdAt to SortOrder.ASC)
                .map(::session)
        }

    override fun expired(now: Long): List<MihonImportSession> =
        db.read { MihonImportSessionsTable.selectAll().where { MihonImportSessionsTable.expiresAt less now }.map(::session) }

    override fun update(session: MihonImportSession): Boolean =
        db.write {
            val stored = sessionRow(session.id) ?: return@write false
            if (stored[MihonImportSessionsTable.revision] != session.revision - 1 ||
                stored[MihonImportSessionsTable.ownerId] != session.owner ||
                stored[MihonImportSessionsTable.kind] != session.kind.name
            ) {
                return@write false
            }
            MihonImportSessionsTable.update({
                (MihonImportSessionsTable.id eq stored[MihonImportSessionsTable.id]) and
                    (MihonImportSessionsTable.revision eq session.revision - 1)
            }) { writeSession(it, session, session.revision) } == 1
        }

    override fun works(sessionId: String): List<MihonImportWork> =
        db.read {
            MihonImportWorksTable
                .selectAll()
                .where { MihonImportWorksTable.sessionId eq sessionId }
                .orderBy(MihonImportWorksTable.position to SortOrder.ASC)
                .map(::work)
        }

    override fun work(
        sessionId: String,
        key: Int,
    ): MihonImportWork? =
        db.read {
            MihonImportWorksTable
                .selectAll()
                .where { (MihonImportWorksTable.sessionId eq sessionId) and (MihonImportWorksTable.position eq key) }
                .singleOrNull()
                ?.let(::work)
        }

    override fun saveWorks(
        sessionId: String,
        works: List<MihonImportWork>,
    ) {
        if (works.isEmpty()) return
        db.write {
            works.forEach { work ->
                val changed =
                    MihonImportWorksTable.update({
                        (MihonImportWorksTable.sessionId eq sessionId) and (MihonImportWorksTable.position eq work.key)
                    }) { writeWork(it, work) }
                check(changed == 1) { "Mihon import work is missing" }
            }
        }
    }

    override fun delete(sessionId: String) =
        db.write {
            MihonImportSessionsTable.deleteWhere { MihonImportSessionsTable.publicId eq sessionId }
            Unit
        }

    override fun mergeWorks(
        sessionId: String,
        work: MihonImportWork,
        mergedKeys: List<Int>,
    ) {
        db.write {
            val changed =
                MihonImportWorksTable.update({
                    (MihonImportWorksTable.sessionId eq sessionId) and (MihonImportWorksTable.position eq work.key)
                }) { writeWork(it, work) }
            check(changed == 1) { "Mihon import work is missing" }
            mergedKeys.chunked(500).forEach { keys ->
                MihonImportWorksTable.deleteWhere {
                    (MihonImportWorksTable.sessionId eq sessionId) and (MihonImportWorksTable.position inList keys)
                }
            }
        }
    }

    override fun credentials(sessionId: String): List<MihonCredential> =
        db.read {
            MihonImportCredentialsTable
                .selectAll()
                .where { MihonImportCredentialsTable.sessionId eq sessionId }
                .orderBy(MihonImportCredentialsTable.provider to SortOrder.ASC)
                .map {
                    MihonCredential(
                        it[MihonImportCredentialsTable.provider],
                        MihonCredentialState.valueOf(it[MihonImportCredentialsTable.state]),
                        it[MihonImportCredentialsTable.accountId],
                        it[MihonImportCredentialsTable.accountName],
                    )
                }
        }

    override fun credential(
        sessionId: String,
        provider: String,
    ): TrackerCredentials? =
        db.read {
            credentialRow(sessionId, provider)?.let {
                TrackerCredentials(
                    cipher.decrypt(it[MihonImportCredentialsTable.accessToken], context(sessionId, provider, "access")),
                    it[MihonImportCredentialsTable.refreshToken]?.let { token ->
                        cipher.decrypt(token, context(sessionId, provider, "refresh"))
                    },
                    it[MihonImportCredentialsTable.expiresAt],
                )
            }
        }

    override fun saveCredential(
        sessionId: String,
        credential: MihonCredential,
    ) = db.write {
        MihonImportCredentialsTable.update({
            (MihonImportCredentialsTable.sessionId eq sessionId) and (MihonImportCredentialsTable.provider eq credential.provider)
        }) {
            it[state] = credential.state.name
            it[accountId] = credential.accountId
            it[accountName] = credential.accountName?.take(MAX_NAME)
        }
        Unit
    }

    override fun deleteCredentials(sessionId: String) =
        db.write {
            MihonImportCredentialsTable.deleteWhere { MihonImportCredentialsTable.sessionId eq sessionId }
            Unit
        }

    private fun sessionRow(id: String): ResultRow? =
        MihonImportSessionsTable.selectAll().where { MihonImportSessionsTable.publicId eq id }.singleOrNull()

    private fun credentialRow(
        sessionId: String,
        provider: String,
    ): ResultRow? =
        MihonImportCredentialsTable
            .selectAll()
            .where { (MihonImportCredentialsTable.sessionId eq sessionId) and (MihonImportCredentialsTable.provider eq provider) }
            .singleOrNull()

    private fun writeSession(
        statement: UpdateBuilder<*>,
        session: MihonImportSession,
        revision: Long,
    ) {
        statement[MihonImportSessionsTable.state] = session.state.name
        statement[MihonImportSessionsTable.ignored] = json.encodeToString(IGNORED, session.ignored)
        statement[MihonImportSessionsTable.sources] = json.encodeToString(SOURCES, session.sources.map(::sourceRecord))
        statement[MihonImportSessionsTable.revision] = revision
        statement[MihonImportSessionsTable.updatedAt] = session.updatedAt
        statement[MihonImportSessionsTable.expiresAt] = session.expiresAt
    }

    private fun writeWork(
        statement: UpdateBuilder<*>,
        work: MihonImportWork,
    ) {
        statement[MihonImportWorksTable.upstreamSource] = work.upstreamSource
        statement[MihonImportWorksTable.upstreamUrl] = work.upstreamUrl
        statement[MihonImportWorksTable.title] = work.title
        statement[MihonImportWorksTable.state] = work.state.name
        statement[MihonImportWorksTable.reason] = work.reason?.name
        statement[MihonImportWorksTable.target] =
            work.target?.let {
                json.encodeToString(
                    TargetRecord.serializer(),
                    TargetRecord(it.sourceId, it.mangaId, it.libraryId, it.title, it.reference),
                )
            }
        statement[MihonImportWorksTable.manual] = work.manual.bit()
        statement[MihonImportWorksTable.personal] =
            json.encodeToString(
                PersonalRecord.serializer(),
                PersonalRecord(
                    work.categories,
                    work.chapters.map {
                        ChapterRecord(
                            it.url,
                            it.name,
                            it.backupNumber,
                            it.read,
                            it.lastPageRead,
                            it.chapterId,
                            it.sourceNumber,
                            it.lastRead,
                            it.belongsToUpstreamWork,
                        )
                    },
                    work.links.map { LinkRecord(it.provider, it.remoteId, it.remoteUrl, it.remoteTitle, it.state.name) },
                ),
            )
        statement[MihonImportWorksTable.reviewGroup] = work.group
        statement[MihonImportWorksTable.customization] =
            work.customization?.let {
                json.encodeToString(CustomizationRecord.serializer(), CustomizationRecord(it.title, it.description, it.alternativeTitles))
            }
        statement[MihonImportWorksTable.result] =
            work.result?.let {
                json.encodeToString(
                    ResultRecord.serializer(),
                    ResultRecord(it.chaptersApplied, it.chaptersUnmatched, it.categoriesAdded, it.admitted, it.error),
                )
            }
    }

    private fun session(row: ResultRow) =
        MihonImportSession(
            id = row[MihonImportSessionsTable.publicId],
            owner = row[MihonImportSessionsTable.ownerId],
            kind = MihonImportKind.valueOf(row[MihonImportSessionsTable.kind]),
            state = MihonImportState.valueOf(row[MihonImportSessionsTable.state]),
            createdAt = row[MihonImportSessionsTable.createdAt],
            updatedAt = row[MihonImportSessionsTable.updatedAt],
            expiresAt = row[MihonImportSessionsTable.expiresAt],
            ignored = json.decodeFromString(IGNORED, row[MihonImportSessionsTable.ignored]),
            sources =
                json.decodeFromString(SOURCES, row[MihonImportSessionsTable.sources]).map {
                    MihonSourceResolution(
                        it.upstreamId,
                        it.name,
                        MihonSourceState.valueOf(it.state),
                        it.sourceId,
                        it.candidates,
                        it.offers.map { offer ->
                            MihonSourceOffer(
                                offer.offerId,
                                offer.catalogRevision,
                                offer.repositoryId,
                                offer.sourceId,
                                offer.name,
                                offer.version,
                            )
                        },
                    )
                },
            revision = row[MihonImportSessionsTable.revision],
        )

    private fun work(row: ResultRow): MihonImportWork {
        val personal = json.decodeFromString(PersonalRecord.serializer(), row[MihonImportWorksTable.personal])

        return MihonImportWork(
            key = row[MihonImportWorksTable.position],
            upstreamSource = row[MihonImportWorksTable.upstreamSource],
            upstreamUrl = row[MihonImportWorksTable.upstreamUrl],
            title = row[MihonImportWorksTable.title],
            state = MihonWorkState.valueOf(row[MihonImportWorksTable.state]),
            reason = row[MihonImportWorksTable.reason]?.let(MihonPendingReason::valueOf),
            target =
                row[MihonImportWorksTable.target]?.let {
                    val target = json.decodeFromString(TargetRecord.serializer(), it)
                    MihonTarget(target.sourceId, target.mangaId, target.libraryId, target.title, target.reference)
                },
            manual = row[MihonImportWorksTable.manual] == 1,
            group = row[MihonImportWorksTable.reviewGroup],
            categories = personal.categories,
            chapters =
                personal.chapters.map {
                    MihonWorkChapter(
                        it.url,
                        it.name,
                        it.backupNumber,
                        it.read,
                        it.lastPageRead,
                        it.chapterId,
                        it.sourceNumber,
                        it.lastRead,
                        it.belongsToUpstreamWork,
                    )
                },
            links =
                personal.links.map {
                    MihonWorkLink(
                        it.provider,
                        it.remoteId,
                        it.remoteUrl,
                        it.remoteTitle,
                        MihonLinkState.valueOf(it.state),
                    )
                },
            result =
                row[MihonImportWorksTable.result]?.let {
                    val result = json.decodeFromString(ResultRecord.serializer(), it)
                    MihonWorkResult(result.chaptersApplied, result.chaptersUnmatched, result.categoriesAdded, result.admitted, result.error)
                },
            customization =
                row[MihonImportWorksTable.customization]?.let {
                    val record = json.decodeFromString(CustomizationRecord.serializer(), it)
                    MihonCustomization(record.title, record.description, record.alternativeTitles)
                },
        )
    }

    private fun sourceRecord(source: MihonSourceResolution) =
        SourceRecord(
            source.upstreamId,
            source.name,
            source.state.name,
            source.sourceId,
            source.candidates,
            source.offers.map { OfferRecord(it.offerId, it.catalogRevision, it.repositoryId, it.sourceId, it.name, it.version) },
        )

    private fun context(
        sessionId: String,
        provider: String,
        part: String,
    ) = "mihon-import-credential:$sessionId:$provider:$part"

    @Serializable
    private data class TargetRecord(
        val sourceId: String,
        val mangaId: String,
        val libraryId: String? = null,
        val title: String? = null,
        val reference: String? = null,
    )

    @Serializable
    private data class ChapterRecord(
        val url: String,
        val name: String,
        val backupNumber: Float,
        val read: Boolean,
        val lastPageRead: Long,
        val chapterId: String? = null,
        val sourceNumber: String? = null,
        val lastRead: Long? = null,
        val belongsToUpstreamWork: Boolean = true,
    )

    @Serializable
    private data class LinkRecord(
        val provider: String,
        val remoteId: String,
        val remoteUrl: String? = null,
        val remoteTitle: String = "",
        val state: String,
    )

    @Serializable
    private data class PersonalRecord(
        val categories: List<String> = emptyList(),
        val chapters: List<ChapterRecord> = emptyList(),
        val links: List<LinkRecord> = emptyList(),
    )

    @Serializable
    private data class ResultRecord(
        val chaptersApplied: Int,
        val chaptersUnmatched: Int,
        val categoriesAdded: Int,
        val admitted: Boolean,
        val error: String? = null,
    )

    @Serializable
    private data class CustomizationRecord(
        val title: String? = null,
        val description: String? = null,
        val alternativeTitles: List<String> = emptyList(),
    )

    @Serializable
    private data class OfferRecord(
        val offerId: String,
        val catalogRevision: Long,
        val repositoryId: String,
        val sourceId: String,
        val name: String,
        val version: String,
    )

    @Serializable
    private data class SourceRecord(
        val upstreamId: String,
        val name: String,
        val state: String,
        val sourceId: String? = null,
        val candidates: List<String> = emptyList(),
        val offers: List<OfferRecord> = emptyList(),
    )

    private companion object {
        const val MAX_NAME = 256
        val json = Json { ignoreUnknownKeys = true }
        val IGNORED = MapSerializer(String.serializer(), Int.serializer())
        val SOURCES = ListSerializer(SourceRecord.serializer())
    }
}
