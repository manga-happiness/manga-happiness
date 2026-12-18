package app.mangahappiness.server.routes.settings

import app.mangahappiness.application.ChapterImportFailure
import app.mangahappiness.domain.models.backup.BackupSettings
import app.mangahappiness.domain.models.library.AutomaticDownloadSettings
import app.mangahappiness.domain.models.library.AutomaticRemovalSettings
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.library.ReadaheadSettings
import app.mangahappiness.domain.models.library.RemovalMode
import app.mangahappiness.domain.models.source.ChallengeSolverSettings
import app.mangahappiness.domain.models.source.repository.RepositoryRefreshSettings
import app.mangahappiness.domain.services.BackupBusinessService
import app.mangahappiness.server.http.InvalidRequest
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.payloads.AutomaticDownloadsBody
import app.mangahappiness.server.payloads.AutomaticDownloadsView
import app.mangahappiness.server.payloads.AutomaticRemovalBody
import app.mangahappiness.server.payloads.AutomaticRemovalView
import app.mangahappiness.server.payloads.BackupSettingsRequest
import app.mangahappiness.server.payloads.BackupSettingsView
import app.mangahappiness.server.payloads.CatalogCacheSettingsBody
import app.mangahappiness.server.payloads.CategoryIds
import app.mangahappiness.server.payloads.CategoryRuleView
import app.mangahappiness.server.payloads.ChallengeSolverSettingsView
import app.mangahappiness.server.payloads.ChapterChecksView
import app.mangahappiness.server.payloads.CheckSettingsBody
import app.mangahappiness.server.payloads.DownloadSettingsBody
import app.mangahappiness.server.payloads.ImportSettingsRequest
import app.mangahappiness.server.payloads.ImportSettingsView
import app.mangahappiness.server.payloads.OpdsSettingsBody
import app.mangahappiness.server.payloads.ReadaheadView
import app.mangahappiness.server.payloads.RepositoryRefreshSettingsBody
import app.mangahappiness.server.payloads.RepositoryRefreshesView
import app.mangahappiness.server.payloads.RunnerSettingsBody
import app.mangahappiness.server.payloads.RunnerSettingsRequest
import app.mangahappiness.server.payloads.TrackerClientView
import app.mangahappiness.server.payloads.WorkNsfwSettingsBody
import app.mangahappiness.server.routes.backups.backupSettingsView
import app.mangahappiness.server.routes.library.checksView
import app.mangahappiness.server.routes.library.downloadsView
import app.mangahappiness.server.routes.library.readaheadView
import app.mangahappiness.server.routes.library.removalView
import app.mangahappiness.server.routes.sources.refreshesView
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable

/** Admin forms that combine more than one setting. Each write joins a single business transaction. */
internal fun Route.settingsPageRoutes() {
    val components = application.components
    val library = components.library
    val sources = components.sources
    val readahead = components.reading.readahead
    val persistence = components.persistence

    route("/api/settings/pages") {
        put("/library") {
            val body = call.receiveJson<LibraryPage>()
            call.respondFresh(
                call.blocking {
                    persistence.writePageSettings {
                        val categories = library.categories.saveDefaults(body.categories.categoryIds.toSet()).sorted()
                        val nsfw = library.classification.savePropagateSourceNsfw(body.nsfw.propagateSourceNsfw)
                        LibraryPage(CategoryIds(categories), WorkNsfwSettingsBody(nsfw))
                    }
                },
            )
        }
        put("/chapter-updates") {
            val body = call.receiveJson<ChapterPage>()
            val checks = library.chapterChecks
            call.respondFresh(
                call.blocking {
                    persistence.writePageSettings {
                        library.categories.saveRule(CategoryUse.CHECK.key, body.rule.rule())
                        checks.saveSettings(body.automatic.settings())
                        ChapterResult(checksView(checks, library.categories))
                    }
                },
            )
        }
        put("/downloads") {
            val body = call.receiveJson<DownloadsPage>()
            val imports = components.imports.service
            val categories = library.categories
            call.respondFresh(
                call.blocking {
                    persistence.writePageSettings {
                        val output = library.management.saveSettings(body.output.settings())
                        categories.saveRule(CategoryUse.DOWNLOAD.key, body.downloads.rule.rule())
                        library.automaticDownloads.saveSettings(
                            AutomaticDownloadSettings(body.downloads.downloadNew, body.downloads.skipDuplicates),
                        )
                        categories.saveRule(CategoryUse.READAHEAD.key, body.readahead.rule.rule())
                        readahead.saveSettings(
                            ReadaheadSettings(body.readahead.count, body.readahead.includeOnline, body.readahead.skipRead),
                        )
                        categories.saveRule(CategoryUse.REMOVAL.key, body.removal.rule.rule())
                        library.automaticRemoval.saveSettings(body.removal.settings())
                        val limits =
                            imports.saveImportSettings(
                                body.imports.maxFileBytes ?: throw ChapterImportFailure(ChapterImportFailure.INVALID_SETTINGS),
                                body.imports.maxSessionBytes ?: throw ChapterImportFailure(ChapterImportFailure.INVALID_SETTINGS),
                                body.imports.maxFiles ?: throw ChapterImportFailure(ChapterImportFailure.INVALID_SETTINGS),
                                body.imports.maxPendingBytes,
                            )
                        DownloadsResult(
                            DownloadSettingsBody.of(output),
                            downloadsView(library.automaticDownloads, categories),
                            readaheadView(readahead, categories),
                            removalView(library.automaticRemoval, categories, components.accounts.userManagement),
                            ImportSettingsView.of(limits),
                        )
                    }
                },
            )
        }
        put("/catalog") {
            val body = call.receiveJson<CatalogPage>()
            val refreshes = sources.repositoryRefreshes
            call.respondFresh(
                call.blocking {
                    persistence.writePageSettings { afterCommit ->
                        val cache = sources.service.saveCatalogCacheSettings(body.cache.settings()) { afterCommit(sources.service, it) }
                        refreshes.saveSettings(RepositoryRefreshSettings(body.repositories.intervalHours))
                        CatalogResult(CatalogCacheSettingsBody.of(cache), refreshesView(refreshes))
                    }
                },
            )
        }
        put("/runner") {
            val body = call.receiveJson<RunnerPage>()
            val runner = sources.runnerAdministration
            val solver = sources.challengeSolver
            val settings = body.runner.settings()
            val limit = ChallengeSolverSettings(body.solver.maxConcurrent)
            call.respondFresh(
                call.blocking {
                    persistence.writePageSettings { afterCommit ->
                        val savedRunner = runner.save(settings) { afterCommit(runner, it) }
                        val savedLimit = solver.save(limit) { afterCommit(solver, it) }
                        RunnerResult(RunnerSettingsBody.of(savedRunner), ChallengeSolverSettingsView.of(savedLimit))
                    }
                },
            )
        }
        put("/integrations") {
            val body = call.receiveJson<IntegrationsPage>()
            val clients = components.trackers.clients
            val opds = components.opds.settings
            if (body.trackers
                    .map(TrackerEdit::provider)
                    .toSet()
                    .size != body.trackers.size
            ) {
                throw InvalidRequest()
            }
            call.respondFresh(
                call.blocking {
                    persistence.writePageSettings {
                        val allowed = opds.save(body.opds.allowed)
                        val editable =
                            clients
                                .clients()
                                .filter { it.required }
                                .map { it.provider }
                                .toSet()
                        if (body.trackers.map(TrackerEdit::provider).toSet() != editable) throw InvalidRequest()
                        for (edit in body.trackers) {
                            when (edit.mode) {
                                EditMode.KEEP -> {
                                    if (edit.clientId != null || edit.clientSecret != null) throw InvalidRequest()
                                }

                                EditMode.REPLACE -> {
                                    clients.save(edit.provider, edit.clientId ?: throw InvalidRequest(), edit.clientSecret, edit.keepSecret)
                                }

                                EditMode.REMOVE -> {
                                    if (edit.clientId != null || edit.clientSecret != null) throw InvalidRequest()
                                    clients.delete(edit.provider)
                                }
                            }
                        }
                        IntegrationsResult(OpdsSettingsBody(allowed), clients.clients().map(TrackerClientView::of))
                    }
                },
            )
        }
        put("/backup") {
            val body = call.receiveJson<BackupPage>()
            val backups = components.backups.service
            call.respondFresh(
                call.blocking {
                    persistence.writePageSettings { afterCommit ->
                        val notify: (() -> Unit) -> Unit = { afterCommit(backups, it) }
                        when (body.password.mode) {
                            EditMode.KEEP -> {
                                if (body.password.value != null) throw InvalidRequest()
                            }

                            EditMode.REPLACE -> {
                                backups.savePassword(body.password.value ?: throw InvalidRequest(), notify)
                            }

                            EditMode.REMOVE -> {
                                if (body.password.value != null) throw InvalidRequest()
                                backups.savePassword(null, notify)
                            }
                        }
                        val schedule = body.schedule
                        backups.saveSettings(
                            BackupSettings(
                                groups = BackupBusinessService.groups(schedule.groups),
                                intervalHours = schedule.intervalHours,
                                usePassword = schedule.usePassword,
                                enabled = schedule.enabled,
                                retention = schedule.retention,
                            ),
                            notify,
                        )
                        BackupResult(backupSettingsView(backups), backups.passwordSet())
                    }
                },
            )
        }
    }
}

private fun AutomaticRemovalBody.settings(): AutomaticRemovalSettings =
    AutomaticRemovalSettings(afterMarkedRead, RemovalMode.valueOf(afterReading), offset, users, trackerMayRemove, removeUnavailable)

@Serializable
private data class LibraryPage(
    val categories: CategoryIds,
    val nsfw: WorkNsfwSettingsBody,
)

@Serializable
private data class ChapterPage(
    val automatic: CheckSettingsBody,
    val rule: CategoryRuleView,
)

@Serializable
private data class ChapterResult(
    val checks: ChapterChecksView,
)

@Serializable
private data class DownloadsPage(
    val output: DownloadSettingsBody,
    val downloads: AutomaticDownloadsBody,
    val readahead: ReadaheadView,
    val removal: AutomaticRemovalBody,
    val imports: ImportSettingsRequest,
)

@Serializable
private data class DownloadsResult(
    val output: DownloadSettingsBody,
    val downloads: AutomaticDownloadsView,
    val readahead: ReadaheadView,
    val removal: AutomaticRemovalView,
    val imports: ImportSettingsView,
)

@Serializable
private data class CatalogPage(
    val cache: CatalogCacheSettingsBody,
    val repositories: RepositoryRefreshSettingsBody,
)

@Serializable
private data class CatalogResult(
    val cache: CatalogCacheSettingsBody,
    val repositories: RepositoryRefreshesView,
)

@Serializable
private data class RunnerPage(
    val runner: RunnerSettingsRequest,
    val solver: ChallengeSolverSettingsView,
)

@Serializable
private data class RunnerResult(
    val runner: RunnerSettingsBody,
    val solver: ChallengeSolverSettingsView,
)

@Serializable
private enum class EditMode { KEEP, REPLACE, REMOVE }

@Serializable
private class TrackerEdit(
    val provider: String,
    val mode: EditMode,
    val clientId: String? = null,
    val clientSecret: String? = null,
    val keepSecret: Boolean = true,
)

@Serializable
private data class IntegrationsPage(
    val opds: OpdsSettingsBody,
    val trackers: List<TrackerEdit>,
)

@Serializable
private data class IntegrationsResult(
    val opds: OpdsSettingsBody,
    val trackers: List<TrackerClientView>,
)

@Serializable
private class PasswordEdit(
    val mode: EditMode,
    val value: String? = null,
)

@Serializable
private data class BackupPage(
    val schedule: BackupSettingsRequest,
    val password: PasswordEdit,
)

@Serializable
private data class BackupResult(
    val schedule: BackupSettingsView,
    val passwordSet: Boolean,
)
