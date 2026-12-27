package app.mangahappiness.server.routes

import app.mangahappiness.server.events.desktopRoutes
import app.mangahappiness.server.events.eventRoutes
import app.mangahappiness.server.routes.account.accountRoutes
import app.mangahappiness.server.routes.account.accountSecurityRoutes
import app.mangahappiness.server.routes.account.authRoutes
import app.mangahappiness.server.routes.account.readingApiKeyRoutes
import app.mangahappiness.server.routes.account.userRoutes
import app.mangahappiness.server.routes.backups.backupRoutes
import app.mangahappiness.server.routes.backups.restoreRoutes
import app.mangahappiness.server.routes.images.realTimeConversionRoutes
import app.mangahappiness.server.routes.imports.chapterImportRoutes
import app.mangahappiness.server.routes.imports.chapterImportSettingsRoutes
import app.mangahappiness.server.routes.library.automationRoutes
import app.mangahappiness.server.routes.library.categoryRoutes
import app.mangahappiness.server.routes.library.chapterMaintenanceRoutes
import app.mangahappiness.server.routes.library.chapterUpdateRoutes
import app.mangahappiness.server.routes.library.libraryUpdateErrorRoutes
import app.mangahappiness.server.routes.library.personalLibraryRoutes
import app.mangahappiness.server.routes.library.workClassificationRoutes
import app.mangahappiness.server.routes.logs.logRoutes
import app.mangahappiness.server.routes.management.managementRoutes
import app.mangahappiness.server.routes.mihon.mihonRoutes
import app.mangahappiness.server.routes.opds.opdsRoutes
import app.mangahappiness.server.routes.opds.opdsSettingsRoutes
import app.mangahappiness.server.routes.preferences.preferencePageRoutes
import app.mangahappiness.server.routes.proxies.proxyRoutes
import app.mangahappiness.server.routes.reader.readerPreferenceRoutes
import app.mangahappiness.server.routes.reader.readerRoutes
import app.mangahappiness.server.routes.reader.readingHistoryRoutes
import app.mangahappiness.server.routes.reader.readingProgressRoutes
import app.mangahappiness.server.routes.readingapi.readingApiDocsRoutes
import app.mangahappiness.server.routes.readingapi.readingApiRoutes
import app.mangahappiness.server.routes.runner.runnerRoutes
import app.mangahappiness.server.routes.settings.settingsPageRoutes
import app.mangahappiness.server.routes.sources.challengeSolverRoutes
import app.mangahappiness.server.routes.sources.repositoryRefreshRoutes
import app.mangahappiness.server.routes.sources.runtimeCompatibilityRoutes
import app.mangahappiness.server.routes.sources.sourceManagementRoutes
import app.mangahappiness.server.routes.sources.sourcePageDeliveryRoutes
import app.mangahappiness.server.routes.storage.storageRoutes
import app.mangahappiness.server.routes.trackers.trackerClientRoutes
import app.mangahappiness.server.routes.trackers.trackerLinkRoutes
import app.mangahappiness.server.routes.trackers.trackerRoutes
import app.mangahappiness.server.routes.web.healthRoutes
import app.mangahappiness.server.routes.web.spaRoutes
import app.mangahappiness.server.routes.webhooks.webhookRoutes
import io.ktor.server.routing.Route

/** Every route of the application; the SPA comes last so API paths are never served as pages. */
fun Route.applicationRoutes() {
    healthRoutes()
    authRoutes()
    accountRoutes()
    accountSecurityRoutes()
    userRoutes()
    readerPreferenceRoutes()
    readingApiKeyRoutes()
    readingProgressRoutes()
    readingHistoryRoutes()
    trackerRoutes()
    trackerLinkRoutes()
    trackerClientRoutes()
    webhookRoutes()
    readingApiRoutes()
    readingApiDocsRoutes()
    managementRoutes()
    personalLibraryRoutes()
    chapterUpdateRoutes()
    categoryRoutes()
    workClassificationRoutes()
    readerRoutes()
    chapterImportRoutes()
    mihonRoutes()
    chapterImportSettingsRoutes()
    storageRoutes()
    sourceManagementRoutes()
    repositoryRefreshRoutes()
    automationRoutes()
    libraryUpdateErrorRoutes()
    chapterMaintenanceRoutes()
    challengeSolverRoutes()
    runnerRoutes()
    settingsPageRoutes()
    preferencePageRoutes()
    proxyRoutes()
    sourcePageDeliveryRoutes()
    realTimeConversionRoutes()
    backupRoutes()
    restoreRoutes()
    logRoutes()
    opdsSettingsRoutes()
    opdsRoutes()
    runtimeCompatibilityRoutes()
    eventRoutes()
    desktopRoutes()
    spaRoutes()
}
