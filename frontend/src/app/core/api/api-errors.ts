import { HttpErrorResponse } from '@angular/common/http';

// Public API error codes mapped to translation keys. Unknown codes and server messages never
// become primary interface text, so private diagnostics are not exposed.
const codes: Record<string, string> = {
  INVALID_PROXY_ADDRESS: 'proxies.errors.INVALID_PROXY_ADDRESS',
  EMPTY_PROXY_COVERAGE: 'proxies.errors.EMPTY_PROXY_COVERAGE',
  PROXY_STALE_REVISION: 'proxies.errors.PROXY_STALE_REVISION',
  PROXY_UNKNOWN: 'proxies.errors.PROXY_UNKNOWN',
  INVALID_PROXY: 'proxies.errors.INVALID_PROXY',
  PROXY_TEST_RATE_LIMITED: 'proxies.errors.PROXY_TEST_RATE_LIMITED',
  SESSION_IDENTITY_PROXY_UNSUPPORTED: 'proxies.errors.SESSION_IDENTITY_PROXY_UNSUPPORTED',
  INVALID_RUNNER_IDLE: 'runner.errors.INVALID_RUNNER_IDLE',
  INVALID_RUNNER_RECYCLE: 'runner.errors.INVALID_RUNNER_RECYCLE',
  INVALID_RUNNER_WORKERS: 'runner.errors.INVALID_RUNNER_WORKERS',
  RUNNER_WORKERS_ABOVE_MAX: 'runner.errors.RUNNER_WORKERS_ABOVE_MAX',
  INVALID_SOLVER_IDLE: 'runner.errors.INVALID_SOLVER_IDLE',
  INVALID_SOLVER_NAME: 'runner.errors.INVALID_SOLVER_NAME',
  INVALID_SOLVER_URL: 'runner.errors.INVALID_SOLVER_URL',
  INVALID_SOLVER_TIMEOUT: 'runner.errors.INVALID_SOLVER_TIMEOUT',
  INVALID_SOLVER_SCOPE: 'runner.errors.INVALID_SOLVER_SCOPE',
  DUPLICATE_SOLVER: 'runner.errors.DUPLICATE_SOLVER',
  TOO_MANY_SOLVERS: 'runner.errors.TOO_MANY_SOLVERS',
  INVALID_OVERFLOW_QUOTA: 'runner.errors.INVALID_OVERFLOW_QUOTA',
  INVALID_STALLED_CLIENT: 'runner.errors.INVALID_STALLED_CLIENT',
  INVALID_ONLINE_IMAGES_PER_READING: 'runner.errors.INVALID_ONLINE_IMAGES_PER_READING',
  RUNNER_RELEASES_DEVELOPMENT: 'runner.errors.RUNNER_RELEASES_DEVELOPMENT',
  RUNNER_RELEASES_NOT_CONFIGURED: 'runner.errors.RUNNER_RELEASES_NOT_CONFIGURED',
  RUNNER_RELEASE_KEY_MISSING: 'runner.errors.RUNNER_RELEASE_KEY_MISSING',
  RUNNER_RELEASE_NOT_FOUND: 'runner.errors.RUNNER_RELEASE_NOT_FOUND',
  RUNNER_RELEASE_NOT_ELIGIBLE: 'runner.errors.RUNNER_RELEASE_NOT_ELIGIBLE',
  RUNNER_RELEASE_INVALID_SIGNATURE: 'runner.errors.RUNNER_RELEASE_INVALID_SIGNATURE',
  RUNNER_RELEASE_INVALID_HASH: 'runner.errors.RUNNER_RELEASE_INVALID_HASH',
  RUNNER_RELEASE_INVALID_MANIFEST: 'runner.errors.RUNNER_RELEASE_INVALID_MANIFEST',
  RUNNER_RELEASE_INVALID_ARCHIVE: 'runner.errors.RUNNER_RELEASE_INVALID_ARCHIVE',
  RUNNER_RELEASE_REDIRECT_REFUSED: 'runner.errors.RUNNER_RELEASE_REDIRECT_REFUSED',
  RUNNER_RELEASE_ORIGIN_UNAVAILABLE: 'runner.errors.RUNNER_RELEASE_ORIGIN_UNAVAILABLE',
  RUNNER_RELEASE_RATE_LIMITED: 'runner.errors.RUNNER_RELEASE_RATE_LIMITED',
  RUNNER_NO_PREVIOUS_RELEASE: 'runner.errors.RUNNER_NO_PREVIOUS_RELEASE',
  RUNNER_RELEASE_BUSY: 'runner.errors.RUNNER_RELEASE_BUSY',
  MIHON_INVALID_FILE: 'mihon.errors.MIHON_INVALID_FILE',
  MIHON_LEGACY_JSON: 'mihon.errors.MIHON_LEGACY_JSON',
  MIHON_FILE_TOO_LARGE: 'mihon.errors.MIHON_FILE_TOO_LARGE',
  MIHON_SESSION_NOT_FOUND: 'mihon.errors.MIHON_SESSION_NOT_FOUND',
  MIHON_SESSION_ACTIVE: 'mihon.errors.MIHON_SESSION_ACTIVE',
  MIHON_INVALID_STATE: 'mihon.errors.MIHON_INVALID_STATE',
  MIHON_WORK_NOT_FOUND: 'mihon.errors.MIHON_WORK_NOT_FOUND',
  MIHON_TARGET_NOT_FOUND: 'mihon.errors.MIHON_TARGET_NOT_FOUND',
  MIHON_UNRESOLVED_WORKS: 'mihon.errors.MIHON_UNRESOLVED_WORKS',
  MIHON_OFFER_NOT_IN_SESSION: 'mihon.errors.MIHON_OFFER_NOT_IN_SESSION',
  MIHON_CREDENTIAL_NOT_FOUND: 'mihon.errors.MIHON_CREDENTIAL_NOT_FOUND',
  MIHON_CONVERSION_RUNNING: 'mihon.errors.MIHON_CONVERSION_RUNNING',
  SOURCE_UPDATE_IN_PROGRESS: 'lifecycleErrors.SOURCE_UPDATE_IN_PROGRESS',
  SOURCE_UNINSTALL_IN_PROGRESS: 'lifecycleErrors.SOURCE_UNINSTALL_IN_PROGRESS',
  SOURCE_ID_CONFLICT: 'lifecycleErrors.SOURCE_ID_CONFLICT',
  SOURCE_ORIGIN_CONFLICT: 'lifecycleErrors.SOURCE_ORIGIN_CONFLICT',
  SOURCE_NOT_INSTALLED: 'lifecycleErrors.SOURCE_NOT_INSTALLED',
  SOURCE_UNAVAILABLE: 'lifecycleErrors.SOURCE_UNAVAILABLE',
  SOURCE_OFFER_EXPIRED: 'lifecycleErrors.SOURCE_OFFER_EXPIRED',
  STALE_SOURCE_REVISION: 'lifecycleErrors.STALE_SOURCE_REVISION',
  SOURCE_VERSION_NOT_NEWER: 'lifecycleErrors.SOURCE_VERSION_NOT_NEWER',
  SOURCE_NEEDS_NEWER_APP: 'lifecycleErrors.SOURCE_NEEDS_NEWER_APP',
  SOURCE_OPERATION_CONFLICT: 'lifecycleErrors.SOURCE_OPERATION_CONFLICT',
  SOURCE_OPERATION_NOT_CANCELLABLE: 'lifecycleErrors.SOURCE_OPERATION_NOT_CANCELLABLE',
  STALE_SOURCE_OPERATION: 'lifecycleErrors.STALE_SOURCE_OPERATION',
  INCOMPATIBLE_VERSION: 'lifecycleErrors.INCOMPATIBLE_VERSION',
  RUNNER_CONTRACT_VIOLATION: 'lifecycleErrors.RUNNER_CONTRACT_VIOLATION',
  DISTRIBUTION_MIGRATION_RETRY_REQUIRED: 'lifecycleErrors.DISTRIBUTION_MIGRATION_RETRY_REQUIRED',
  PACKAGE_STAGING_UNAVAILABLE: 'lifecycleErrors.PACKAGE_STAGING_UNAVAILABLE',
  PACKAGE_CONTENT_MISSING: 'errors.PACKAGE_CONTENT_MISSING',
  PACKAGE_STORAGE_UNAVAILABLE: 'errors.PACKAGE_STORAGE_UNAVAILABLE',
  PACKAGE_OPERATION_FAILED: 'errors.PACKAGE_OPERATION_FAILED',
  SOURCE_PREPARATION_FAILED: 'errors.PACKAGE_OPERATION_FAILED',
  SOURCE_ACTIVATION_FAILED: 'errors.PACKAGE_OPERATION_FAILED',
  INCOMPATIBLE_SOURCE_CONTRACT: 'sourceManager.installationStatus.INCOMPATIBLE',
  INVALID_TRANSFER_RECEIPT: 'errors.INVALID_TRANSFER_RECEIPT',
  RUNTIME_INSTALLATION_PENDING: 'errors.RUNTIME_INSTALLATION_PENDING',
  STALE_RUNNER_INSTANCE: 'errors.RUNTIME_INSTALLATION_PENDING',
  REPOSITORY_HEADERS_UNAVAILABLE: 'lifecycleErrors.REPOSITORY_HEADERS_UNAVAILABLE',
  TRANSFER_CAPACITY: 'lifecycleErrors.TRANSFER_CAPACITY',
  INVALID_ARGUMENT: 'lifecycleErrors.INVALID_ARGUMENT',
  STALE_LIBRARY_BINDING: 'lifecycleErrors.STALE_LIBRARY_BINDING',
  STALE_WORK_METADATA: 'workEditor.errors.STALE_WORK_METADATA',
  INVALID_WORK_TITLE: 'workEditor.errors.INVALID_WORK_TITLE',
  INVALID_WORK_DESCRIPTION: 'workEditor.errors.INVALID_WORK_DESCRIPTION',
  TOO_MANY_WORK_TITLES: 'workEditor.errors.TOO_MANY_WORK_TITLES',
  INVALID_COVER_FILE: 'coverUpload.errors.INVALID_COVER_FILE',
  COVER_FILE_TOO_LARGE: 'coverUpload.errors.COVER_FILE_TOO_LARGE',
  LIBRARY_SOURCE_UNKNOWN: 'lifecycleErrors.LIBRARY_SOURCE_UNKNOWN',
  NO_CHAPTERS: 'lifecycleErrors.NO_CHAPTERS',
  INVALID_CHAPTER_LIST: 'lifecycleErrors.INVALID_CHAPTER_LIST',
  CATEGORY_NAME_TAKEN: 'automationErrors.CATEGORY_NAME_TAKEN',
  CATEGORY_NOT_FOUND: 'automationErrors.CATEGORY_NOT_FOUND',
  INVALID_CATEGORY_NAME: 'automationErrors.INVALID_CATEGORY_NAME',
  CHECK_ALREADY_RUNNING: 'automationErrors.CHECK_ALREADY_RUNNING',
  CHECK_RUN_NOT_FOUND: 'automationErrors.CHECK_RUN_NOT_FOUND',
  NOTHING_TO_RETRY: 'automationErrors.NOTHING_TO_RETRY',
  INVALID_CRON: 'automationErrors.INVALID_CRON',
  CRON_NEVER_FIRES: 'automationErrors.CRON_NEVER_FIRES',
  CRON_TOO_FREQUENT: 'automationErrors.CRON_TOO_FREQUENT',
  REFRESH_ALREADY_RUNNING: 'automationErrors.REFRESH_ALREADY_RUNNING',
  CONVERSION_ALREADY_RUNNING: 'automationErrors.CONVERSION_ALREADY_RUNNING',
  INVALID_IMAGE_FORMAT: 'automationErrors.INVALID_IMAGE_FORMAT',
  INVALID_IMAGE_QUALITY: 'automationErrors.INVALID_IMAGE_QUALITY',
  EMPTY_IMAGE_SOURCE_FORMATS: 'automationErrors.EMPTY_IMAGE_SOURCE_FORMATS',
  INVALID_IMAGE_SOURCE_FORMATS: 'automationErrors.INVALID_IMAGE_SOURCE_FORMATS',
  REAL_TIME_CONVERSION_STALE_REVISION: 'realTimeConversion.errors.REAL_TIME_CONVERSION_STALE_REVISION',
  REAL_TIME_CONVERSION_UNKNOWN_RULE: 'realTimeConversion.errors.REAL_TIME_CONVERSION_UNKNOWN_RULE',
  EMPTY_CONVERSION_CONSUMERS: 'realTimeConversion.errors.EMPTY_CONVERSION_CONSUMERS',
  INVALID_CONVERSION_SLOTS: 'realTimeConversion.errors.INVALID_CONVERSION_SLOTS',
  INVALID_CONTAINER_TARGET: 'automationErrors.INVALID_CONTAINER_TARGET',
  WEBHOOK_NOT_FOUND: 'automationErrors.WEBHOOK_NOT_FOUND',
  DELIVERY_NOT_FOUND: 'automationErrors.DELIVERY_NOT_FOUND',
  WEBHOOK_INVALID_NAME: 'automationErrors.WEBHOOK_INVALID_NAME',
  WEBHOOK_INVALID_URL: 'automationErrors.WEBHOOK_INVALID_URL',
  WEBHOOK_INVALID_HEADER: 'automationErrors.WEBHOOK_INVALID_HEADER',
  WEBHOOK_RESTRICTED_HEADER: 'automationErrors.WEBHOOK_RESTRICTED_HEADER',
  WEBHOOK_INVALID_TEMPLATE: 'automationErrors.WEBHOOK_INVALID_TEMPLATE',
  WEBHOOK_INVALID_EVENT: 'automationErrors.WEBHOOK_INVALID_EVENT',
  WEBHOOK_TOO_LARGE: 'automationErrors.WEBHOOK_TOO_LARGE',
  INVALID_AUTOMATION_SETTINGS: 'automationErrors.INVALID_AUTOMATION_SETTINGS',
  INVALID_IMPORT_SETTINGS: 'settings.imports.invalid',
  LIBRARY_BINDING_CONFLICT: 'lifecycleErrors.LIBRARY_BINDING_CONFLICT',
  MIGRATION_TARGET_UNAVAILABLE: 'lifecycleErrors.MIGRATION_TARGET_UNAVAILABLE',
  MIGRATION_SELECTION_EXPIRED: 'lifecycleErrors.MIGRATION_SELECTION_EXPIRED',
  CLEANUP_PENDING: 'lifecycleErrors.CLEANUP_PENDING',
  CLEANUP_STORAGE_FAILED: 'lifecycleErrors.CLEANUP_STORAGE_FAILED',
  CANCELLED: 'lifecycleErrors.CANCELLED',
  HTTP_ERROR: 'lifecycleErrors.HTTP_ERROR',
  STALE_REPOSITORY: 'lifecycleErrors.STALE_REPOSITORY',
  REPOSITORY_URL_CONFLICT: 'lifecycleErrors.REPOSITORY_URL_CONFLICT',
  REPOSITORY_IN_USE: 'lifecycleErrors.REPOSITORY_IN_USE',
  REPOSITORY_AUTHENTICATION_REQUIRED: 'lifecycleErrors.HTTP_UNAUTHORIZED',
  REPOSITORY_ACCESS_DENIED: 'lifecycleErrors.HTTP_FORBIDDEN',
  REPOSITORY_INDEX_NOT_FOUND: 'lifecycleErrors.HTTP_NOT_FOUND',
  REPOSITORY_RATE_LIMITED: 'lifecycleErrors.HTTP_RATE_LIMITED',
  REPOSITORY_UNREACHABLE: 'lifecycleErrors.HTTP_ERROR',
  REPOSITORY_TEST_TIMEOUT: 'lifecycleErrors.REPOSITORY_TEST_TIMEOUT',
  INVALID_REPOSITORY_CONFIGURATION: 'lifecycleErrors.INVALID_REPOSITORY_CONFIGURATION',
  INVALID_REPOSITORY_INDEX: 'lifecycleErrors.INVALID_REPOSITORY_INDEX',
  INCOMPATIBLE_REPOSITORY_INDEX: 'lifecycleErrors.INCOMPATIBLE_REPOSITORY_INDEX',
  INTERVENTION_REQUIRED: 'lifecycleErrors.INTERVENTION_REQUIRED',
  INVALID_SOURCE_PACKAGE: 'lifecycleErrors.INVALID_SOURCE_PACKAGE',
  INVALID_REQUEST: 'errors.INVALID_REQUEST',
  PAYLOAD_TOO_LARGE: 'errors.PAYLOAD_TOO_LARGE',
  LOG_FILTER_INVALID: 'logs.errors.LOG_FILTER_INVALID',
  LOG_SETTINGS_INVALID: 'logs.errors.LOG_SETTINGS_INVALID',
  BACKUP_NOT_FOUND: 'backups.errors.BACKUP_NOT_FOUND',
  BACKUP_INVALID_FILE: 'backups.errors.BACKUP_INVALID_FILE',
  BACKUP_UNSUPPORTED_FORMAT: 'backups.errors.BACKUP_UNSUPPORTED_FORMAT',
  BACKUP_PASSWORD_REQUIRED: 'backups.errors.BACKUP_PASSWORD_REQUIRED',
  BACKUP_WRONG_PASSWORD: 'backups.errors.BACKUP_WRONG_PASSWORD',
  BACKUP_CORRUPTED: 'backups.errors.BACKUP_CORRUPTED',
  BACKUP_NEWER_SCHEMA: 'backups.errors.BACKUP_NEWER_SCHEMA',
  BACKUP_UNSUPPORTED_SCHEMA: 'backups.errors.BACKUP_UNSUPPORTED_SCHEMA',
  BACKUP_ALREADY_RUNNING: 'backups.errors.BACKUP_ALREADY_RUNNING',
  BACKUP_INSUFFICIENT_SPACE: 'backups.errors.BACKUP_INSUFFICIENT_SPACE',
  BACKUP_FAILED: 'backups.errors.BACKUP_FAILED',
  BACKUP_INVALID_GROUPS: 'backups.errors.BACKUP_INVALID_GROUPS',
  BACKUP_INVALID_INTERVAL: 'backups.errors.BACKUP_INVALID_INTERVAL',
  BACKUP_INVALID_RETENTION: 'backups.errors.BACKUP_INVALID_RETENTION',
  BACKUP_INVALID_PASSWORD: 'backups.errors.BACKUP_INVALID_PASSWORD',
  RESTORE_NOT_FOUND: 'backups.errors.RESTORE_NOT_FOUND',
  RESTORE_IN_PROGRESS: 'backups.errors.RESTORE_IN_PROGRESS',
  RESTORE_INVALID_STEP: 'backups.errors.RESTORE_INVALID_STEP',
  RESTORE_SOURCES_RUNNING: 'backups.errors.RESTORE_SOURCES_RUNNING',
  RESTORE_INVALID_SELECTION: 'backups.errors.RESTORE_INVALID_SELECTION',
  RESTORE_UNDO_UNAVAILABLE: 'backups.errors.RESTORE_UNDO_UNAVAILABLE',
  RESTORE_NO_ADMIN: 'backups.errors.RESTORE_NO_ADMIN',
  INVALID_PREFERENCE: 'errors.INVALID_PREFERENCE',
  STALE_JOB: 'errors.STALE_JOB',
  INVALID_STATE: 'errors.INVALID_STATE',
  CHAPTER_NOT_FOUND: 'errors.CHAPTER_NOT_FOUND',
  RUNTIME_UNAVAILABLE: 'errors.RUNTIME_UNAVAILABLE',
  RUNNER_ISOLATION_UNAVAILABLE: 'runner.errors.RUNNER_ISOLATION_UNAVAILABLE',
  BROWSER_UNAVAILABLE: 'errors.BROWSER_UNAVAILABLE',
  INTERVENTION_EXPIRED: 'errors.INTERVENTION_EXPIRED',
  INTERVENTION_CANCEL_UNAVAILABLE: 'errors.INTERVENTION_CANCEL_UNAVAILABLE',
  LIBRARY_NOT_FOUND: 'library.notFound',
  LIBRARY_REMOVAL_PENDING: 'library.removalPending',
  LIBRARY_REMOVAL_FILES_FAILED: 'library.removalFilesFailed',
  CATALOG_EXPIRED: 'catalog.expired',
  CATALOG_SUPERSEDED: 'catalog.superseded',
  CATALOG_CAPACITY: 'catalog.capacity',
  QUERY_REQUIRED: 'search.queryRequired',
  CHALLENGE_SOLVER_TIMEOUT: 'errors.CHALLENGE_SOLVER_TIMEOUT',
  SERVER_BLOCKED: 'errors.SERVER_BLOCKED',
  SOURCE_LIMITED: 'errors.SOURCE_LIMITED',
  OPERATION_RESULT_EXPIRED: 'errors.OPERATION_RESULT_EXPIRED',
  CHALLENGE_REPLAY_BLOCKED: 'errors.CHALLENGE_REPLAY_BLOCKED',
  TIMEOUT: 'errors.TIMEOUT',
  INVALID_IMAGE: 'errors.INVALID_IMAGE',
  INVALID_RESPONSE: 'errors.INVALID_RESPONSE',
  BROWSER_FAILED: 'interventions.ended.BROWSER_FAILED',
  BROWSER_LOST: 'interventions.ended.BROWSER_LOST',
  COVER_TOO_LARGE: 'errors.COVER_TOO_LARGE',
  TRUNCATED_IMAGE: 'errors.TRUNCATED_IMAGE',
  COVER_NOT_FOUND: 'errors.COVER_NOT_FOUND',
  STORAGE_OPERATION_IN_PROGRESS: 'storage.errors.STORAGE_OPERATION_IN_PROGRESS',
  STORAGE_PARTIAL_CLEANUP: 'storage.errors.STORAGE_PARTIAL_CLEANUP',
  STORAGE_UNAVAILABLE: 'storage.errors.STORAGE_UNAVAILABLE',
  CHAPTER_OUTPUT_NOT_FOUND: 'storage.errors.CHAPTER_OUTPUT_NOT_FOUND',
  CHAPTER_OUTPUT_CHANGED: 'storage.errors.CHAPTER_OUTPUT_CHANGED',
  SETUP_REQUIRED: 'accountErrors.SETUP_REQUIRED',
  SETUP_ALREADY_COMPLETED: 'accountErrors.SETUP_ALREADY_COMPLETED',
  INVALID_CREDENTIALS: 'accountErrors.INVALID_CREDENTIALS',
  TOO_MANY_ATTEMPTS: 'accountErrors.TOO_MANY_ATTEMPTS',
  UNAUTHENTICATED: 'accountErrors.UNAUTHENTICATED',
  FORBIDDEN: 'accountErrors.FORBIDDEN',
  USERNAME_TAKEN: 'accountErrors.USERNAME_TAKEN',
  USER_NOT_FOUND: 'accountErrors.USER_NOT_FOUND',
  API_KEY_NOT_FOUND: 'apiKeys.errors.API_KEY_NOT_FOUND',
  API_KEY_INVALID_SCOPE: 'apiKeys.errors.API_KEY_INVALID_SCOPE',
  API_KEY_INVALID_NAME: 'apiKeys.errors.API_KEY_INVALID_NAME',
  CURRENT_PASSWORD_INVALID: 'accountErrors.CURRENT_PASSWORD_INVALID',
  INVALID_SECOND_FACTOR: 'accountErrors.INVALID_SECOND_FACTOR',
  SECOND_FACTOR_ACTIVE: 'accountErrors.SECOND_FACTOR_ACTIVE',
  SECOND_FACTOR_NOT_ACTIVE: 'accountErrors.SECOND_FACTOR_NOT_ACTIVE',
  SECOND_FACTOR_SETUP_EXPIRED: 'accountErrors.SECOND_FACTOR_SETUP_EXPIRED',
  SESSION_NOT_FOUND: 'accountErrors.SESSION_NOT_FOUND',
  LAST_ADMINISTRATOR: 'accountErrors.LAST_ADMINISTRATOR',
  INVALID_USERNAME: 'accountErrors.INVALID_USERNAME',
  INVALID_PASSWORD: 'accountErrors.INVALID_PASSWORD',
  INVALID_ROLE: 'accountErrors.INVALID_ROLE',
  READING_EXPIRED: 'readerErrors.READING_EXPIRED',
  CHAPTER_UNAVAILABLE: 'readerErrors.CHAPTER_UNAVAILABLE',
  VERIFICATION_REQUIRED: 'readerErrors.VERIFICATION_REQUIRED',
  VERIFICATION_NOT_FOUND: 'readerErrors.VERIFICATION_NOT_FOUND',
  IMAGE_NOT_FOUND: 'readerErrors.IMAGE_NOT_FOUND',
  INVALID_DOUBLE_PAGE_START: 'readerErrors.INVALID_DOUBLE_PAGE_START',
  INVALID_READER_MODE: 'readerErrors.INVALID_OPTIONS',
  INVALID_READER_DIRECTION: 'readerErrors.INVALID_OPTIONS',
  INVALID_READER_FIT: 'readerErrors.INVALID_OPTIONS',
  INVALID_READER_WORK: 'readerErrors.INVALID_OPTIONS',
  PROGRESS_CONFLICT: 'progressErrors.PROGRESS_CONFLICT',
  INVALID_PROGRESS_CHAPTER: 'progressErrors.INVALID_CHAPTER',
  INVALID_PROGRESS_POSITION: 'progressErrors.INVALID_POSITION',
  INVALID_PROGRESS_STATE: 'progressErrors.INVALID_STATE',
  INVALID_PROGRESS_REVISION: 'progressErrors.INVALID_POSITION',
  TRACKER_AUTHENTICATION_REQUIRED: 'trackerErrors.AUTHENTICATION_REQUIRED',
  TRACKER_INVALID_CREDENTIALS: 'trackerErrors.INVALID_CREDENTIALS',
  TRACKER_UNAVAILABLE: 'trackerErrors.UNAVAILABLE',
  TRACKER_RATE_LIMITED: 'trackerErrors.RATE_LIMITED',
  TRACKER_REJECTED: 'trackerErrors.REJECTED',
  TRACKER_REDIRECT_REFUSED: 'trackerErrors.REDIRECT_REFUSED',
  INVALID_TRACKER_CLIENT: 'trackerErrors.INVALID_CLIENT',
  INVALID_TRACKER_WORK: 'trackerErrors.INVALID_WORK',
  INVALID_TRACKER_LINK: 'trackerErrors.INVALID_LINK',
  TRACKER_LINK_NOT_FOUND: 'trackerErrors.LINK_NOT_FOUND',
  TRACKER_WORK_NOT_IN_LIBRARY: 'trackerErrors.NOT_IN_LIBRARY',
  UNKNOWN_TRACKER: 'trackerErrors.UNKNOWN',
  TRACKER_NOT_CONFIGURED: 'trackerErrors.NOT_CONFIGURED',
  TRACKER_CONNECTION_NOT_FOUND: 'trackerErrors.CONNECTION_NOT_FOUND',
  TRACKER_AUTHORIZATION_EXPIRED: 'trackerErrors.AUTHORIZATION_EXPIRED',
  INVALID_TRACKER_QUERY: 'trackerErrors.INVALID_QUERY',
  INVALID_TRACKER_LIBRARY_SYNC: 'trackerErrors.INVALID_LIBRARY_SYNC',
  INVALID_TRACKER_CONNECTION: 'trackerErrors.INVALID_CONNECTION',
};

// Sanitized upstream HTTP statuses that the server forwards for localized diagnostics.
const upstreamStatuses: Record<number, string> = {
  401: 'lifecycleErrors.HTTP_UNAUTHORIZED',
  403: 'lifecycleErrors.HTTP_FORBIDDEN',
  404: 'lifecycleErrors.HTTP_NOT_FOUND',
  429: 'lifecycleErrors.HTTP_RATE_LIMITED',
};

/** Translation key for a public error code stored on a resource (repository, operation...). */
export function errorCodeMessage(code: string | null | undefined): string {
  return (code && codes[code]) || 'errors.generic';
}

/**
 * Translation key for an answer without a public code: the application's own body of an unexpected failure, or
 * text, which the application never answers an API request with, so something in front of it did.
 */
function uncodedMessage({ status, error: body }: HttpErrorResponse): string {
  if (body && typeof body === 'object' && 'path' in body && 'timestamp' in body) {
    return status >= 500 ? 'errors.serverFailure' : 'errors.generic';
  }

  // A page answered as a success fails while it is parsed as JSON, and Angular keeps its text apart.
  const text: unknown = body && typeof body === 'object' && 'text' in body ? body.text : body;

  return typeof text === 'string' && text.trim() ? 'errors.foreignResponse' : 'errors.generic';
}

/** Translation key for a failed request. */
export function errorMessage(error: unknown): string {
  if (error instanceof HttpErrorResponse) {
    const body: unknown = error.error;

    if (body && typeof body === 'object' && 'code' in body && typeof body.code === 'string') {
      if (body.code === 'HTTP_ERROR' && 'httpStatus' in body) {
        const status = typeof body.httpStatus === 'number' ? body.httpStatus : undefined;

        if (status !== undefined && upstreamStatuses[status]) {
          return upstreamStatuses[status];
        }
      }

      return errorCodeMessage(body.code);
    }

    if (error.status === 0) {
      return 'errors.connection';
    }

    return uncodedMessage(error);
  }

  return 'errors.generic';
}

export const notFound = (error: unknown) => error instanceof HttpErrorResponse && error.status === 404;

/** The public code of a failed request, if it answered one. */
export function errorCode(error: unknown): string | undefined {
  const body: unknown = error instanceof HttpErrorResponse ? error.error : undefined;

  return body && typeof body === 'object' && 'code' in body && typeof body.code === 'string' ? body.code : undefined;
}

/**
 * When the source of a failed request answers again, if it says so (epoch milliseconds): the end of its pause of
 * verifications for `SERVER_BLOCKED`, or of the wait its site imposed for `SOURCE_LIMITED`.
 */
export function pausedUntil(error: unknown): number | null {
  const body: unknown = error instanceof HttpErrorResponse ? error.error : null;

  return body && typeof body === 'object' && 'pausedUntil' in body && typeof body.pausedUntil === 'number' ? body.pausedUntil : null;
}

/** A translated message: its key and interpolation parameters. */
export interface TranslatedMessage {
  key: string;
  params?: Record<string, unknown>;
}

/**
 * Translated message of a failed request; throttling (`TOO_MANY_ATTEMPTS`) carries the remaining wait and
 * a tracker that refused this server (`TRACKER_REDIRECT_REFUSED`) the address to register there.
 */
export function failureMessage(error: unknown): TranslatedMessage {
  if (error instanceof HttpErrorResponse) {
    const body: unknown = error.error;

    if (
      body &&
      typeof body === 'object' &&
      'code' in body &&
      body.code === 'TOO_MANY_ATTEMPTS' &&
      'retryAfterSeconds' in body &&
      typeof body.retryAfterSeconds === 'number'
    ) {
      return {
        key: 'accountErrors.TOO_MANY_ATTEMPTS',
        params: { seconds: body.retryAfterSeconds },
      };
    }

    if (
      body &&
      typeof body === 'object' &&
      'code' in body &&
      body.code === 'TRACKER_REDIRECT_REFUSED' &&
      'redirectUri' in body &&
      typeof body.redirectUri === 'string'
    ) {
      return { key: 'trackerErrors.REDIRECT_REFUSED', params: { url: body.redirectUri } };
    }
  }

  return { key: errorMessage(error) };
}
