import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { DownloadsApi } from '../api/downloads-api.js';
import { LibraryUpdateErrorsApi } from '../api/library-update-errors-api.js';
import { RuntimeApi } from '../api/runtime-api.js';
import type { Snapshot } from '../api/runtime.models.js';
import { jobTerminal } from '../api/downloads.models.js';
import { SourceAvailability } from '../source-availability/source-availability.js';
import { AuthSession } from '../auth/auth-session.js';
import { LibraryEntries } from '../library/library-entries.js';
import { SseCoordinator } from './sse-coordinator.js';

const pendingStates = ['WAITING_FOR_BROWSER', 'WAITING_FOR_HUMAN', 'VALIDATING', 'AUTO_SOLVING'];

const emptySnapshot = (): Snapshot => ({ cursor: 0, jobs: [], sessions: [], interventions: [] });

type Projection = 'snapshot' | 'library' | 'update-errors';

class ProjectionRefreshes {
  readonly pending = new Set<Projection>();
  readonly running = new Map<Projection, Promise<void>>();
}

/**
 * Owns the tab's authorized projection of jobs, sessions and interventions. The elected tab
 * applies SSE snapshots directly. Followers read the same projection through their own session.
 */
@Injectable({ providedIn: 'root' })
export class RuntimeStatus {
  private readonly downloadsApi = inject(DownloadsApi);
  private readonly runtimeApi = inject(RuntimeApi);
  private readonly updateErrorsApi = inject(LibraryUpdateErrorsApi);
  private readonly sources = inject(SourceAvailability);
  private readonly auth = inject(AuthSession);
  private readonly library = inject(LibraryEntries);
  private readonly snapshotState = signal<Snapshot>(emptySnapshot());
  private readonly connectionState = signal('connection.connecting');
  private readonly backupRevisionState = signal(0);
  private readonly backupListeners = new Set<() => void>();
  private readonly logsRevisionState = signal(0);
  private readonly chapterStatusRevisionState = signal(0);
  private readonly readingHistoryRevisionState = signal(0);
  private readonly updatesRevisionState = signal(0);
  private readonly chapterUpdatesListeners = new Set<(discoveries: boolean) => void>();
  private readonly readingHistoryListeners = new Set<() => void>();
  private readonly logsListeners = new Set<() => void>();
  private readonly chapterMaintenanceListeners = new Set<() => void>();
  private readonly importsListeners = new Set<() => void>();
  private readonly updateErrorsState = signal(0);
  private readonly updateErrorsListeners = new Set<() => void>();
  private readonly coordinator = new SseCoordinator({
    openEvents: () => this.runtimeApi.events(),
    status: (status, reconnected) => {
      this.connectionState.set(`connection.${status}`);

      if (reconnected) {
        void this.reconcile();
      }
    },
    invalidate: (area, revision) => {
      if (area === 'updates') {
        this.updatesRevisionState.update((value) => value + 1);
        this.chapterUpdatesListeners.forEach((listener) => listener(true));

        return;
      }

      if (area === 'reading-history') {
        this.readingHistoryRevisionState.update((value) => value + 1);
        this.readingHistoryListeners.forEach((listener) => listener());

        return;
      }

      if (area === 'chapter-status') {
        this.chapterStatusRevisionState.update((value) => value + 1);
        this.chapterUpdatesListeners.forEach((listener) => listener(false));
        this.readingHistoryListeners.forEach((listener) => listener());

        return;
      }

      if (area === 'backup') {
        if (this.auth.hasRole('admin')) {
          this.backupRevisionState.update((value) => value + 1);
          this.backupListeners.forEach((listener) => listener());
        }

        return;
      }

      if (area === 'logs') {
        if (this.auth.hasRole('admin')) {
          this.logsRevisionState.update((value) => Math.max(value + 1, revision ?? 0));
          this.logsListeners.forEach((listener) => listener());
        }

        return;
      }

      if (area === 'chapter-maintenance') {
        if (this.auth.hasRole('admin')) {
          this.chapterMaintenanceListeners.forEach((listener) => listener());
        }

        return;
      }

      if (!this.auth.hasRole('curator')) {
        return;
      }

      if (area === 'imports') {
        this.importsListeners.forEach((listener) => listener());

        return;
      }

      if (area === 'library-update-errors') {
        void this.schedule('update-errors');
        this.updateErrorsListeners.forEach((listener) => listener());

        return;
      }

      if (area === 'source-management') {
        void this.sources.reloadSourceManagement();
      } else if (area === 'library' || revision === undefined || revision > this.snapshot().cursor) {
        void this.schedule(area);
      }
    },
    snapshot: (data) => this.receiveSnapshot(data),
    session: (reason) => this.auth.revalidateEventsSession(reason === 'changed'),
  });
  private refreshes = new ProjectionRefreshes();
  private initialization: Promise<void> | undefined;

  readonly snapshot = this.snapshotState.asReadonly();
  readonly chapterStatusRevision = this.chapterStatusRevisionState.asReadonly();
  readonly readingHistoryRevision = this.readingHistoryRevisionState.asReadonly();
  readonly updatesRevision = this.updatesRevisionState.asReadonly();

  onChapterUpdatesChange(listener: (discoveries: boolean) => void): () => void {
    this.chapterUpdatesListeners.add(listener);

    return () => this.chapterUpdatesListeners.delete(listener);
  }

  /** The screen shows live chapter progress as well as the history records themselves. */
  onReadingHistoryChange(listener: () => void): () => void {
    this.readingHistoryListeners.add(listener);

    return () => this.readingHistoryListeners.delete(listener);
  }

  /** Grows when backups, their schedule or a restore changed (administrators only). */
  readonly backupRevision = this.backupRevisionState.asReadonly();
  /** Changes whenever the backend log buffer receives records (administrators only); never carries records. */
  readonly logsRevision = this.logsRevisionState.asReadonly();

  /** Calls [listener] on every backup change the event stream reports; returns the function that stops it. */
  onBackupChange(listener: () => void): () => void {
    this.backupListeners.add(listener);

    return () => this.backupListeners.delete(listener);
  }

  /** Calls [listener] on every log notice the event stream reports; returns the function that stops it. */
  onLogsChange(listener: () => void): () => void {
    this.logsListeners.add(listener);

    return () => this.logsListeners.delete(listener);
  }

  /**
   * Calls [listener] on every chapter maintenance notice the event stream reports (administrators
   * only); the notice carries only a revision, so the owner reads the runs through the API.
   * Returns the function that stops it.
   */
  /** The chapter imports changed: the queue, the history or the drafts (curators and administrators only). */
  onImportsChange(listener: () => void): () => void {
    this.importsListeners.add(listener);

    return () => this.importsListeners.delete(listener);
  }

  /** The works with a failed chapter check changed, or a run started or ended (curators and administrators only). */
  onLibraryUpdateErrorsChange(listener: () => void): () => void {
    this.updateErrorsListeners.add(listener);

    return () => this.updateErrorsListeners.delete(listener);
  }

  onChapterMaintenanceChange(listener: () => void): () => void {
    this.chapterMaintenanceListeners.add(listener);

    return () => this.chapterMaintenanceListeners.delete(listener);
  }

  /** Translation key of the SSE connection state. */
  readonly connection = this.connectionState.asReadonly();
  readonly activeJobs = computed(() => this.snapshotState().jobs.filter((job) => !jobTerminal(job.status)).length);
  /** How many library works have a failed chapter check, whatever the filters of their page. */
  readonly updateErrors = this.updateErrorsState.asReadonly();
  readonly pending = computed(() => this.snapshotState().interventions.filter((i) => pendingStates.includes(i.state)));

  constructor() {
    const stop = this.auth.onAuthorizationChange(() => {
      this.clear();

      if (this.auth.authenticated()) {
        this.coordinator.restartStream();
        void this.initialize();
      } else {
        this.coordinator.leave();
      }
    });
    const stopAnnouncements = this.auth.onSessionAnnouncement(() => this.coordinator.announceSessionChange());

    inject(DestroyRef).onDestroy(() => {
      stop();
      stopAnnouncements();
      this.clear();
      this.coordinator.dispose();
    });
  }

  /** Joins the election and loads the authorized state, including on a late join. */
  initialize(): Promise<void> {
    if (!this.auth.authenticated()) {
      return Promise.resolve();
    }

    this.initialization ??= this.reconcile();
    this.coordinator.join();

    return this.initialization;
  }

  /** Reloads the download snapshot following an explicit application action. */
  refresh(): Promise<void> {
    return this.auth.hasRole('curator') ? this.schedule('snapshot') : Promise.resolve();
  }

  /** Reloads sessions and interventions; failures are reported to the caller. */
  async refreshRuntime() {
    const refreshes = this.refreshes;
    const snapshot = await this.runtimeApi.runtime();

    if (this.refreshes === refreshes && this.auth.hasRole('curator')) {
      this.accept(snapshot);
    }
  }

  private clear() {
    this.refreshes = new ProjectionRefreshes();
    this.initialization = undefined;
    this.snapshotState.set(emptySnapshot());
    this.updateErrorsState.set(0);
  }

  private async reconcile() {
    const sources = this.sources.reloadSources();

    if (this.auth.hasRole('curator')) {
      await Promise.all([
        sources,
        this.refresh(),
        this.sources.reloadSourceManagement(),
        this.schedule('library'),
        this.schedule('update-errors'),
      ]);
    } else {
      await sources;
    }
  }

  private schedule(area: Projection) {
    const refreshes = this.refreshes;

    refreshes.pending.add(area);
    const running = refreshes.running.get(area);

    if (running) {
      return running;
    }

    const refresh = Promise.resolve().then(() => this.drain(area, refreshes));

    refreshes.running.set(area, refresh);

    return refresh;
  }

  private async drain(area: Projection, refreshes: ProjectionRefreshes) {
    while (this.refreshes === refreshes && refreshes.pending.delete(area)) {
      try {
        if (area === 'library') {
          await this.library.reload();
        } else if (area === 'update-errors') {
          const { total } = await this.updateErrorsApi.count();

          if (this.refreshes === refreshes) {
            this.updateErrorsState.set(total);
          }
        } else {
          const snapshot = await this.downloadsApi.snapshot();

          if (this.refreshes === refreshes) {
            this.accept(snapshot);
          }
        }
      } catch {
        // The next invalidation or reconciliation can retry a failed read.
      }
    }

    refreshes.running.delete(area);
  }

  private receiveSnapshot(data: string): number | undefined {
    if (!this.auth.hasRole('curator')) {
      return;
    }

    try {
      const snapshot = JSON.parse(data) as Snapshot;

      if (
        Number.isSafeInteger(snapshot.cursor) &&
        Array.isArray(snapshot.jobs) &&
        Array.isArray(snapshot.sessions) &&
        Array.isArray(snapshot.interventions)
      ) {
        this.accept(snapshot);

        return snapshot.cursor;
      }
    } catch {
      // The following valid snapshot can still be applied.
    }

    return undefined;
  }

  private accept(snapshot: Snapshot) {
    if (snapshot.cursor < this.snapshotState().cursor) {
      return;
    }

    const watched = this.sources.busySources();
    const blockers = (value: Snapshot) =>
      JSON.stringify(
        value.jobs
          .filter((job) => watched.has(job.sourceId))
          .map((job) => [job.id, job.status])
          .sort(([a], [b]) => String(a).localeCompare(String(b))),
      );
    const changed = watched.size > 0 && blockers(snapshot) !== blockers(this.snapshotState());

    this.snapshotState.set(snapshot);

    if (changed) {
      void this.sources.reloadSourceManagement();
    }
  }
}
