import { HttpErrorResponse } from '@angular/common/http';
import { DOCUMENT, DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { RestoreApi } from '../../../core/api/restore-api.js';
import type { RestoreOptions, RestoreOverview, RestoreSession } from '../../../core/api/restore.models.js';

/** How often the wizard reads the session while confirmed sources install. */
const INSTALL_POLL_MS = 1500;
/** How often the wizard asks whether the server is back after applying a restore. */
const RESTART_POLL_MS = 2000;

/** Query parameter of the restore page loaded again after the server came back. */
export const RESTORED_PARAMETER = 'restored';

/**
 * The restore wizard state: the session kept by the server (so closing the browser loses nothing),
 * one action at a time, and polling while confirmed sources install. Results of an older request
 * never replace a newer one.
 */
@Injectable()
export class RestoreWizard {
  private readonly api = inject(RestoreApi);
  private readonly document = inject(DOCUMENT);
  private readonly overviewState = signal<RestoreOverview | null>(null);
  private readonly busyState = signal(false);
  private readonly errorState = signal('');
  private readonly uploadingState = signal(false);
  private readonly restartedState = signal(false);
  private restartPoll: ReturnType<typeof setTimeout> | undefined;
  private operation = 0;
  private poll: ReturnType<typeof setTimeout> | undefined;
  private alive = true;

  readonly overview = this.overviewState.asReadonly();
  readonly session = computed<RestoreSession | null>(() => this.overviewState()?.session ?? null);
  readonly busy = this.busyState.asReadonly();
  readonly uploading = this.uploadingState.asReadonly();
  /** Translation key of the last failure. */
  readonly error = this.errorState.asReadonly();
  /** True once the server came back after the restore this page applied. */
  readonly restarted = this.restartedState.asReadonly();
  /** True while the restore is applied and the server restarts to swap the database. */
  readonly restarting = computed(() => this.session()?.step === 'APPLYING');
  readonly installing = computed(() => this.session()?.sources.some((source) => source.state === 'INSTALLING') ?? false);

  constructor() {
    inject(DestroyRef).onDestroy(() => {
      this.alive = false;
      clearTimeout(this.poll);
      clearTimeout(this.restartPoll);
    });
  }

  async load(): Promise<void> {
    const token = ++this.operation;

    try {
      const value = await this.api.overview();

      if (this.alive && token === this.operation) {
        this.publish(value);
        this.errorState.set('');
      }
    } catch (error) {
      if (this.alive && token === this.operation) {
        this.errorState.set(errorMessage(error));
      }
    }
  }

  /**
   * Starts the restore with "Manter downloads" and sends its file, as one action; a session left
   * without a file (a failed upload) only receives the file again.
   */
  async begin(keepDownloads: boolean, file: Blob): Promise<boolean> {
    this.uploadingState.set(true);

    try {
      return await this.run(async () => {
        if (!this.session()) {
          await this.api.start(keepDownloads);
        }

        try {
          await this.api.upload(file);
        } catch (error) {
          // The session started; show it so the file can be sent again.
          const current = await this.api.overview();

          if (this.alive) {
            this.publish(current);
          }

          throw error;
        }

        return this.api.overview();
      });
    } finally {
      if (this.alive) {
        this.uploadingState.set(false);
      }
    }
  }

  open(password: string | null) {
    return this.run(() => this.api.open(password));
  }

  reviewSources() {
    return this.run(() => this.api.reviewSources());
  }

  /** Changes part of the restorer's choices, keeping the others as the session has them. */
  options(patch: Partial<RestoreOptions>) {
    const current = this.session()?.options;

    if (!current) {
      return Promise.resolve(false);
    }

    return this.run(() => this.api.options({ ...current, ...patch }));
  }

  install(sourceIds: string[]) {
    return this.run(() => this.api.install(sourceIds));
  }

  finishSources() {
    return this.run(() => this.api.finishSources());
  }

  select(libraryId: string, selected: boolean) {
    return this.run(() => this.api.select(libraryId, selected));
  }

  replaceSource(libraryId: string, sourceId: string, mangaId: string) {
    return this.run(() => this.api.replaceSource(libraryId, sourceId, mangaId));
  }

  finishWorks() {
    return this.run(() => this.api.finishWorks());
  }

  assign(jobIds: string[], libraryId: string | null, chapterId: string | null, remove = false) {
    return this.run(() => this.api.assign(jobIds, libraryId, chapterId, remove));
  }

  acceptSuggestions() {
    return this.run(() => this.api.acceptSuggestions());
  }

  finishDownloads() {
    return this.run(() => this.api.finishDownloads());
  }

  apply() {
    return this.run(() => this.api.apply());
  }

  /** Leaves the report of the last restore for a new one; the report and the undo stay available. */
  startAnother() {
    this.restartedState.set(false);

    return this.cancel();
  }

  cancel() {
    return this.run(async () => {
      await this.api.cancel();

      return this.api.overview();
    });
  }

  undo() {
    return this.run(async () => {
      await this.api.undo();

      return this.api.overview();
    });
  }

  private publish(value: RestoreOverview) {
    const wasApplying = this.overviewState()?.session?.step === 'APPLYING';

    this.overviewState.set(value);
    clearTimeout(this.poll);

    if (value.session?.sources.some((source) => source.state === 'INSTALLING')) {
      this.poll = setTimeout(() => void this.load(), INSTALL_POLL_MS);
    }

    if (value.session?.step === 'APPLYING') {
      this.awaitRestart();
    } else if (wasApplying) {
      this.restartedState.set(true);
      this.reloadApplication();
    }
  }

  /**
   * Starts the application again on the restore page once the server is back: everything this tab
   * loaded before (sources and installations, library, preferences, cached works) describes the
   * replaced database, and the event stream may still be waiting to reconnect.
   */
  private reloadApplication() {
    const url = new URL(this.document.location.href);

    url.search = `?${RESTORED_PARAMETER}=1`;
    url.hash = '';
    this.document.location.replace(url.toString());
  }

  /**
   * While the restore is applied the server stops and starts again to swap the database; the session
   * leaves "applying" only after that swap, so the wizard keeps asking for it until it does. Failures
   * (the server down, a proxy without a backend) only mean it is not back yet; an ended session means
   * it is back and this account must sign in again, which the authentication flow takes over.
   */
  private awaitRestart() {
    if (this.restartPoll !== undefined) {
      return;
    }

    const tick = async () => {
      try {
        const value = await this.api.overview();

        if (!this.alive) {
          return;
        }

        this.restartPoll = undefined;
        this.publish(value);

        return;
      } catch (error) {
        if (!this.alive) {
          return;
        }

        if (error instanceof HttpErrorResponse && error.status === 401) {
          this.restartPoll = undefined;
          this.restartedState.set(true);

          return;
        }
      }

      this.restartPoll = setTimeout(() => void tick(), RESTART_POLL_MS);
    };

    this.restartPoll = setTimeout(() => void tick(), RESTART_POLL_MS);
  }

  private async run(action: () => Promise<RestoreOverview>): Promise<boolean> {
    if (this.busyState()) {
      return false;
    }

    const token = ++this.operation;

    this.busyState.set(true);
    this.errorState.set('');

    try {
      const value = await action();

      if (this.alive && token === this.operation) {
        this.publish(value);
      }

      return true;
    } catch (error) {
      if (this.alive) {
        this.errorState.set(errorMessage(error));
      }

      return false;
    } finally {
      if (this.alive) {
        this.busyState.set(false);
      }
    }
  }
}
