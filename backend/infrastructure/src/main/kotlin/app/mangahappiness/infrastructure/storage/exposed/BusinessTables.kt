package app.mangahappiness.infrastructure.storage.exposed

import app.mangahappiness.infrastructure.storage.exposed.tables.AttemptsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.BackupSettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.BusinessWriterTable
import app.mangahappiness.infrastructure.storage.exposed.tables.CatalogCacheSettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChallengeSolverSettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChallengeSolversTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterCheckItemsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterCheckRunsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterCheckSettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterDiscoveriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterDiscoveryItemsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterImportItemsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterImportSessionsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterImportSettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterMaintenanceItemsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterMaintenanceRunCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterMaintenanceRunsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterProgressTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterUpdateItemsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.DomainEventsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadCandidatesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadedChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.InterventionsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.JobsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.KnownDevicesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.LibraryAutomationSettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.LibraryUpdateErrorsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.LogSettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.MangasTable
import app.mangahappiness.infrastructure.storage.exposed.tables.MihonImportCredentialsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.MihonImportSessionsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.MihonImportWorksTable
import app.mangahappiness.infrastructure.storage.exposed.tables.OpdsSettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.OutboundProxiesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.OutboundProxyCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.OutputRemovalsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.PagesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.PendingRemovalsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ProxySettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.QueueEventsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ReaderPreferencesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ReaderWorkPreferencesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ReadingApiKeysTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ReadingHistoryTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RealTimeConversionRuleConsumersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RealTimeConversionRuleSourcesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RealTimeConversionRulesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RealTimeConversionSettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RemovalRuleUsersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RepositoryHeadersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RepositoryRefreshSettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RunnerReleasesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RunnerSettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RuntimeSessionsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SecretKeyCheckTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerCategoryRulesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerDefaultCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryAliasesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryChapterThumbnailsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryCoversTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntryCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryTitlesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceAdmissionBarriersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceInstallationsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceJobCleanupTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceOffersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceOperationsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourcePageDeliveryTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourcePreferencesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceProxyModesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceRepositoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.TrackerClientsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.TrackerConnectionsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.TrackerLinksTable
import app.mangahappiness.infrastructure.storage.exposed.tables.TrackerOperationsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserDefaultCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserLibraryEntryCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserLibraryPreferencesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserRecoveryCodesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserSessionsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WebhookDeliveriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WebhookEventsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WebhookHeadersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WebhooksTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WorkClassificationSettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WorkFolderMovesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WorkFoldersTable
import org.jetbrains.exposed.v1.core.Table

/** Every table of the business schema, in the order of the migrations. */
internal object BusinessTables {
    val all: List<Table> =
        listOf(
            SettingsTable,
            SourcePreferencesTable,
            MangasTable,
            JobsTable,
            PagesTable,
            AttemptsTable,
            RuntimeSessionsTable,
            InterventionsTable,
            QueueEventsTable,
            ChaptersTable,
            CatalogCacheSettingsTable,
            SourceRepositoriesTable,
            SourceOffersTable,
            SourceInstallationsTable,
            OutboundProxiesTable,
            OutboundProxyCategoriesTable,
            SourceProxyModesTable,
            SourcePageDeliveryTable,
            ProxySettingsTable,
            SourceOperationsTable,
            SourceAdmissionBarriersTable,
            SourceJobCleanupTable,
            ServerLibraryEntriesTable,
            ServerLibraryAliasesTable,
            BusinessWriterTable,
            ChallengeSolverSettingsTable,
            ChallengeSolversTable,
            ServerLibraryCoversTable,
            ServerLibraryChapterThumbnailsTable,
            UsersTable,
            UserSessionsTable,
            KnownDevicesTable,
            UserRecoveryCodesTable,
            ReaderPreferencesTable,
            ReaderWorkPreferencesTable,
            ChapterProgressTable,
            SecretKeyCheckTable,
            TrackerClientsTable,
            TrackerConnectionsTable,
            RepositoryHeadersTable,
            TrackerLinksTable,
            TrackerOperationsTable,
            ServerLibraryChaptersTable,
            ChapterDiscoveriesTable,
            ChapterDiscoveryItemsTable,
            ChapterUpdateItemsTable,
            ServerCategoriesTable,
            ServerLibraryEntryCategoriesTable,
            ServerCategoryRulesTable,
            ChapterCheckSettingsTable,
            ChapterCheckRunsTable,
            ChapterCheckItemsTable,
            LibraryAutomationSettingsTable,
            RemovalRuleUsersTable,
            PendingRemovalsTable,
            WebhooksTable,
            WebhookHeadersTable,
            WebhookDeliveriesTable,
            ReadingApiKeysTable,
            ChapterImportSessionsTable,
            ChapterImportItemsTable,
            ChapterImportSettingsTable,
            RepositoryRefreshSettingsTable,
            UserLibraryEntriesTable,
            UserCategoriesTable,
            UserLibraryEntryCategoriesTable,
            UserLibraryPreferencesTable,
            DomainEventsTable,
            WebhookEventsTable,
            BackupSettingsTable,
            MihonImportSessionsTable,
            MihonImportWorksTable,
            MihonImportCredentialsTable,
            RunnerSettingsTable,
            RunnerReleasesTable,
            LogSettingsTable,
            DownloadedChaptersTable,
            OutputRemovalsTable,
            DownloadCandidatesTable,
            ServerDefaultCategoriesTable,
            UserDefaultCategoriesTable,
            WorkClassificationSettingsTable,
            ReadingHistoryTable,
            ChapterMaintenanceRunsTable,
            ChapterMaintenanceRunCategoriesTable,
            ChapterMaintenanceItemsTable,
            RealTimeConversionRulesTable,
            RealTimeConversionRuleConsumersTable,
            RealTimeConversionRuleSourcesTable,
            RealTimeConversionSettingsTable,
            OpdsSettingsTable,
            LibraryUpdateErrorsTable,
            WorkFoldersTable,
            WorkFolderMovesTable,
            ServerLibraryTitlesTable,
        )
}
