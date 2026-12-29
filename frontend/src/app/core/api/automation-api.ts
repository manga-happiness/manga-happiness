import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type {
  AutomaticCheckSettings,
  AutomaticDownloads,
  AutomaticRemoval,
  ChapterChecks,
  CheckItemsPage,
  CheckMode,
  CheckRun,
  ChapterMaintenanceOverview,
  ContainerConversionRequest,
  ImageFormatRequest,
  MaintenanceRun,
  Readahead,
  ReadaheadOptions,
  RepositoryRefreshes,
  RepositoryRefreshRun,
  RepositoryRefreshSettings,
  WorkSchedule,
} from './automation.models.js';
import type { CategoryIds, CategoryRule } from './categories.models.js';
import { request, segment } from './http-request.js';

/** Library automation (administrators); curators only read a work's schedule and check it now. */
@Injectable({ providedIn: 'root' })
export class AutomationApi {
  private readonly http = inject(HttpClient);

  checks(signal?: AbortSignal) {
    return request(this.http.get<ChapterChecks>('api/automation/checks'), signal);
  }

  saveCheckSettings(value: AutomaticCheckSettings) {
    return request(this.http.put<ChapterChecks>('api/automation/checks/settings', value));
  }

  /** A page of the works of a chapter check, in check order, after the page [cursor] names. */
  checkItems(runId: string, cursor: string | null, signal?: AbortSignal) {
    const query = cursor ? `?cursor=${encodeURIComponent(cursor)}` : '';

    return request(this.http.get<CheckItemsPage>(`api/automation/checks/runs/${segment(runId)}/items${query}`), signal);
  }

  saveCheckRule(rule: CategoryRule) {
    return request(this.http.put<ChapterChecks>('api/automation/checks/rule', rule));
  }

  runCheck(libraryId?: string) {
    return request(this.http.post<CheckRun>('api/automation/checks/run', { libraryId: libraryId ?? null }));
  }

  repositoryRefreshes(signal?: AbortSignal) {
    return request(this.http.get<RepositoryRefreshes>('api/automation/repositories'), signal);
  }

  saveRepositoryRefreshSettings(value: RepositoryRefreshSettings) {
    return request(this.http.put<RepositoryRefreshes>('api/automation/repositories/settings', value));
  }

  runRepositoryRefresh() {
    return request(this.http.post<RepositoryRefreshRun>('api/automation/repositories/run', {}));
  }

  downloads() {
    return request(this.http.get<AutomaticDownloads>('api/automation/downloads'));
  }

  saveDownloads(value: AutomaticDownloads) {
    return request(this.http.put<AutomaticDownloads>('api/automation/downloads', value));
  }

  readahead() {
    return request(this.http.get<Readahead>('api/automation/readahead'));
  }

  saveReadahead(value: ReadaheadOptions) {
    return request(this.http.put<Readahead>('api/automation/readahead', value));
  }

  saveReadaheadRule(rule: CategoryRule) {
    return request(this.http.put<Readahead>('api/automation/readahead/rule', rule));
  }

  removal() {
    return request(this.http.get<AutomaticRemoval>('api/automation/removal'));
  }

  saveRemoval(value: AutomaticRemoval) {
    return request(this.http.put<AutomaticRemoval>('api/automation/removal', value));
  }

  defaultCategories() {
    return request(this.http.get<CategoryIds>('api/automation/default-categories'));
  }

  saveDefaultCategories(categoryIds: readonly string[]) {
    return request(this.http.put<CategoryIds>('api/automation/default-categories', { categoryIds }));
  }

  /** The active or last run of each chapter maintenance (administrators). */
  chapterMaintenance(signal?: AbortSignal) {
    return request(this.http.get<ChapterMaintenanceOverview>('api/automation/chapter-maintenance'), signal);
  }

  /** Starts an image format conversion; answers 409 `CONVERSION_ALREADY_RUNNING` while any maintenance holds the slot. */
  startImageFormat(value: ImageFormatRequest) {
    return request(this.http.post<MaintenanceRun>('api/automation/chapter-maintenance/image-format', value));
  }

  /** Starts a container conversion; answers 409 `CONVERSION_ALREADY_RUNNING` while any maintenance holds the slot. */
  startContainerConversion(value: ContainerConversionRequest) {
    return request(this.http.post<MaintenanceRun>('api/automation/chapter-maintenance/container', value));
  }

  /** Cancels the active maintenance of any kind; idempotent, answers the runs like the read. */
  cancelChapterMaintenance() {
    return request(this.http.post<ChapterMaintenanceOverview>('api/automation/chapter-maintenance/cancel', {}));
  }

  workSchedule(libraryId: string) {
    return request(this.http.get<WorkSchedule>(`api/library/entries/${segment(libraryId)}/check-schedule`));
  }

  saveWorkSchedule(libraryId: string, mode: CheckMode, fixedDays: number | null) {
    return request(this.http.put<WorkSchedule>(`api/library/entries/${segment(libraryId)}/check-schedule`, { mode, fixedDays }));
  }
}
