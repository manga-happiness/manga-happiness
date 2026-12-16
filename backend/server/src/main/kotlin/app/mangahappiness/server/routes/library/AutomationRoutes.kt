package app.mangahappiness.server.routes.library

import app.mangahappiness.application.AutomationFailure
import app.mangahappiness.application.services.AutomaticDownloadService
import app.mangahappiness.application.services.AutomaticRemovalService
import app.mangahappiness.application.services.CategoryService
import app.mangahappiness.application.services.ChapterCheckCoordinator
import app.mangahappiness.application.services.ReadaheadService
import app.mangahappiness.application.services.UserManagementService
import app.mangahappiness.domain.models.library.AutomaticDownloadSettings
import app.mangahappiness.domain.models.library.AutomaticRemovalSettings
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.library.ChapterCheckRun
import app.mangahappiness.domain.models.library.ChapterCheckSettings
import app.mangahappiness.domain.models.library.CheckIntervalMode
import app.mangahappiness.domain.models.library.ReadaheadSettings
import app.mangahappiness.domain.models.library.RemovalMode
import app.mangahappiness.domain.models.library.WorkCheckSchedule
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.payloads.AutomaticDownloadsBody
import app.mangahappiness.server.payloads.AutomaticDownloadsView
import app.mangahappiness.server.payloads.AutomaticRemovalBody
import app.mangahappiness.server.payloads.AutomaticRemovalView
import app.mangahappiness.server.payloads.CategoryIds
import app.mangahappiness.server.payloads.CategoryRuleView
import app.mangahappiness.server.payloads.ChapterChecksView
import app.mangahappiness.server.payloads.CheckItemView
import app.mangahappiness.server.payloads.CheckRunView
import app.mangahappiness.server.payloads.CheckSettingsBody
import app.mangahappiness.server.payloads.ReadaheadView
import app.mangahappiness.server.payloads.RemovalUserView
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

/**
 * Chapter checks, automatic downloads, automatic removal and default categories of the library for curators
 * and administrators.
 */
fun Route.automationRoutes() {
    val components = application.components
    val checks = components.library.chapterChecks
    val categories = components.library.categories
    val automaticDownloads = components.library.automaticDownloads
    val automaticRemoval = components.library.automaticRemoval
    val users = components.accounts.userManagement
    val readahead = components.reading.readahead

    get("/api/automation/removal") {
        call.respondFresh(call.blocking { removalView(automaticRemoval, categories, users) })
    }
    put("/api/automation/removal") {
        val body = call.receiveJson<AutomaticRemovalBody>()
        val view =
            call.blocking {
                val settings =
                    AutomaticRemovalSettings(
                        body.afterMarkedRead,
                        RemovalMode.valueOf(body.afterReading),
                        body.offset,
                        body.users,
                        body.trackerMayRemove,
                        body.removeUnavailable,
                    )
                categories.saveRule(CategoryUse.REMOVAL.key, body.rule.rule())
                automaticRemoval.saveSettings(settings)
                removalView(automaticRemoval, categories, users)
            }
        call.respondFresh(view)
    }
    get("/api/automation/downloads") {
        call.respondFresh(call.blocking { downloadsView(automaticDownloads, categories) })
    }
    put("/api/automation/downloads") {
        val body = call.receiveJson<AutomaticDownloadsBody>()
        val view =
            call.blocking {
                categories.saveRule(CategoryUse.DOWNLOAD.key, body.rule.rule())
                automaticDownloads.saveSettings(AutomaticDownloadSettings(body.downloadNew, body.skipDuplicates))
                downloadsView(automaticDownloads, categories)
            }
        call.respondFresh(view)
    }
    get("/api/automation/readahead") {
        call.respondFresh(call.blocking { readaheadView(readahead, categories) })
    }

    put("/api/automation/readahead") {
        val body = call.receiveJson<ReadaheadBody>()
        call.respondFresh(
            call.blocking {
                readahead.saveSettings(ReadaheadSettings(body.count, body.includeOnline, body.skipRead))
                readaheadView(readahead, categories)
            },
        )
    }

    put("/api/automation/readahead/rule") {
        val body = call.receiveJson<CategoryRuleView>()
        call.respondFresh(
            call.blocking {
                categories.saveRule(CategoryUse.READAHEAD.key, body.rule())
                readaheadView(readahead, categories)
            },
        )
    }

    get("/api/automation/default-categories") {
        call.respondFresh(CategoryIds(call.blocking { categories.defaults() }.sorted()))
    }
    put("/api/automation/default-categories") {
        val body = call.receiveJson<CategoryIds>()
        call.respondFresh(CategoryIds(call.blocking { categories.saveDefaults(body.categoryIds.toSet()) }.sorted()))
    }
    get("/api/automation/checks") {
        call.respondFresh(call.blocking { checksView(checks, categories) })
    }
    put("/api/automation/checks/settings") {
        val body = call.receiveJson<CheckSettingsBody>()
        val view =
            call.blocking {
                checks.saveSettings(body.settings())
                checksView(checks, categories)
            }
        call.respondFresh(view)
    }
    put("/api/automation/checks/rule") {
        val body = call.receiveJson<CategoryRuleView>()
        val view =
            call.blocking {
                categories.saveRule(CategoryUse.CHECK.key, body.rule())
                checksView(checks, categories)
            }
        call.respondFresh(view)
    }
    get("/api/automation/checks/runs/{runId}/items") {
        val runId = call.pathParameter("runId")
        val cursor = call.request.queryParameters["cursor"]
        val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: DEFAULT_ITEM_PAGE
        val management = components.library.management
        val page =
            call.blocking {
                val found = checks.items(runId, cursor, limit) ?: throw AutomationFailure(AutomationFailure.CHECK_RUN_NOT_FOUND)
                CheckItemsPageView(management.checkWorks(found.items).map(CheckItemView::of), found.next)
            }
        call.respondFresh(page)
    }
    post("/api/automation/checks/run") {
        val body = call.receiveJson<CheckRunBody>()
        call.respondJson(CheckRunView.of(call.blocking { checks.startManual(body.libraryId) }))
    }
    get("/api/library/entries/{id}/check-schedule") {
        val id = call.pathParameter("id")
        call.respondFresh(WorkScheduleView.of(call.blocking { checks.schedule(id) }))
    }
    put("/api/library/entries/{id}/check-schedule") {
        val id = call.pathParameter("id")
        val body = call.receiveJson<WorkScheduleBody>()
        call.respondJson(WorkScheduleView.of(call.blocking { checks.saveMode(id, CheckIntervalMode.valueOf(body.mode), body.fixedDays) }))
    }
}

internal fun removalView(
    automaticRemoval: AutomaticRemovalService,
    categories: CategoryService,
    users: UserManagementService,
): AutomaticRemovalView {
    val value = automaticRemoval.settings()
    return AutomaticRemovalView(
        value.afterMarkedRead,
        value.afterReading.name,
        value.offset,
        value.users,
        value.trackerMayRemove,
        value.removeUnavailable,
        value.disabledReason,
        CategoryRuleView.of(categories.rule(CategoryUse.REMOVAL.key)),
        users.list().map { RemovalUserView(it.id, it.username.value, it.disabled) }.sortedBy { it.username.lowercase() },
    )
}

internal fun downloadsView(
    automaticDownloads: AutomaticDownloadService,
    categories: CategoryService,
): AutomaticDownloadsView {
    val settings = automaticDownloads.settings()
    return AutomaticDownloadsView(
        settings.downloadNew,
        settings.skipDuplicates,
        CategoryRuleView.of(categories.rule(CategoryUse.DOWNLOAD.key)),
    )
}

internal fun checksView(
    checks: ChapterCheckCoordinator,
    categories: CategoryService,
): ChapterChecksView {
    val settings = checks.settings()
    return ChapterChecksView(
        settings.enabled,
        settings.expression.text,
        settings.skipUnread,
        settings.skipNotStarted,
        settings.skipCompleted,
        settings.skipCancelled,
        settings.skipHiatus,
        checks.nextFires(),
        CategoryRuleView.of(categories.rule(CategoryUse.CHECK.key)),
        checks.running()?.let(CheckRunView::of),
        checks.latest()?.let(CheckRunView::of),
    )
}

@Serializable
private data class CheckItemsPageView(
    val items: List<CheckItemView>,
    val next: String?,
)

@Serializable
private data class CheckRunBody(
    val libraryId: String? = null,
)

@Serializable
private data class WorkScheduleView(
    val mode: String,
    val fixedDays: Int?,
    val intervalDays: Int?,
    val predictedDate: String?,
) {
    companion object {
        fun of(value: WorkCheckSchedule) =
            WorkScheduleView(value.mode.name, value.fixedDays, value.intervalDays, value.predictedDate?.toString())
    }
}

@Serializable
private data class WorkScheduleBody(
    val mode: String,
    val fixedDays: Int? = null,
)

internal fun readaheadView(
    readahead: ReadaheadService,
    categories: CategoryService,
): ReadaheadView {
    val settings = readahead.settings()
    return ReadaheadView(
        settings.count,
        settings.includeOnline,
        settings.skipRead,
        CategoryRuleView.of(categories.rule(CategoryUse.READAHEAD.key)),
    )
}

@Serializable
private data class ReadaheadBody(
    val count: Int,
    val includeOnline: Boolean,
    val skipRead: Boolean,
)

private const val DEFAULT_ITEM_PAGE = 50
