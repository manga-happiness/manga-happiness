import { HttpErrorResponse } from '@angular/common/http';
import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { AutomationApi } from '../../../core/api/automation-api.js';
import type {
  ChapterMaintenanceOverview,
  ContainerConversionRequest,
  ImageFormatRequest,
  MaintenanceKind,
  MaintenanceRun,
} from '../../../core/api/automation.models.js';
import { maintenanceActive } from '../../../core/api/automation.models.js';
import { errorMessage } from '../../../core/api/api-errors.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';

/** The action being sent now: starting one kind of maintenance, or cancelling the active run. */
export type ChapterMaintenanceAction = 'start-image-format' | 'start-container' | 'cancel';

/** A failed action, with the maintenance it belongs to, so only that section shows it. */
export interface ChapterMaintenanceError {
  readonly kind: MaintenanceKind;
  /** Translation key. */
  readonly message: string;
}

/**
 * The active or last run shown on the administrator maintenance page for the
 * image format conversion and of the container conversion, each with the chapter in progress, and
 * the start and cancel actions. Only one maintenance of any kind runs at a time. The
 * `chapter-maintenance` event carries only a revision and fires about once per second while a
 * chapter is processed, so every notice reads the runs again through the API, one request at a
 * time: notices that arrive during a read collapse into a single read sent after it. A run older
 * than the one shown for its kind (an earlier revision of it, or a run started before it) never
 * replaces it. Nothing here is a saved setting.
 */
@Injectable()
export class ChapterMaintenanceState {
  private readonly api = inject(AutomationApi);
  private readonly runtime = inject(RuntimeStatus);
  private readonly imageFormatState = signal<MaintenanceRun | null>(null);
  private readonly containerState = signal<MaintenanceRun | null>(null);
  private readonly loadedState = signal(false);
  private readonly loadErrorState = signal('');
  private readonly busyState = signal<ChapterMaintenanceAction | null>(null);
  private readonly errorState = signal<ChapterMaintenanceError | null>(null);
  private fetching: Promise<void> | null = null;
  private pending = false;
  private alive = true;
  /** Grows with every run an action returned, so an empty read sent before it cannot hide it. */
  private actions = 0;

  /** The active or last image format conversion, or null before the first one. */
  readonly imageFormat = this.imageFormatState.asReadonly();
  /** The active or last container conversion, or null before the first one. */
  readonly container = this.containerState.asReadonly();
  readonly loaded = this.loadedState.asReadonly();
  /** Translation key of the last failed read. */
  readonly loadError = this.loadErrorState.asReadonly();
  /** The action being sent, or null. */
  readonly busy = this.busyState.asReadonly();
  /** The last failed action, or null. */
  readonly error = this.errorState.asReadonly();
  /** The run of any kind holding the single maintenance slot (running or cancelling), or null. */
  readonly active = computed(() => {
    const runs = [this.imageFormatState(), this.containerState()].filter((run) => maintenanceActive(run)) as MaintenanceRun[];

    return runs.reduce<MaintenanceRun | null>((latest, run) => (latest && latest.startedAt >= run.startedAt ? latest : run), null);
  });

  constructor() {
    const stop = this.runtime.onChapterMaintenanceChange(() => void this.load());

    inject(DestroyRef).onDestroy(() => {
      stop();
      this.alive = false;
    });
  }

  /** Reads the runs; a read requested while another one runs is sent once that one ends. */
  load(): Promise<void> {
    if (this.fetching) {
      this.pending = true;

      return this.fetching;
    }

    this.fetching = this.drain().finally(() => (this.fetching = null));

    return this.fetching;
  }

  /** Starts an image format conversion; resolves whether the server accepted it. */
  startImageFormat(request: ImageFormatRequest): Promise<boolean> {
    return this.start('IMAGE_FORMAT', () =>
      this.api.startImageFormat({ ...request, categoryIds: [...request.categoryIds], sourceFormats: [...request.sourceFormats] }),
    );
  }

  /** Starts a container conversion; resolves whether the server accepted it. */
  startContainer(request: ContainerConversionRequest): Promise<boolean> {
    return this.start('CONTAINER', () => this.api.startContainerConversion({ ...request, categoryIds: [...request.categoryIds] }));
  }

  /** Cancels the active run of any kind; the server keeps what was already converted. */
  async cancel(): Promise<void> {
    const active = this.active();

    if (this.busyState() || !active) {
      return;
    }

    this.busyState.set('cancel');
    this.errorState.set(null);

    try {
      const overview = await this.api.cancelChapterMaintenance();

      if (overview.imageFormat || overview.container) {
        this.actions++;
        this.acceptAll(overview);
      } else {
        void this.load();
      }
    } catch (error) {
      if (this.alive) {
        this.errorState.set({ kind: active.kind, message: errorMessage(error) });
      }
    } finally {
      if (this.alive) {
        this.busyState.set(null);
      }
    }
  }

  private async start(kind: MaintenanceKind, send: () => Promise<MaintenanceRun>): Promise<boolean> {
    if (this.busyState() || this.active()) {
      return false;
    }

    this.busyState.set(kind === 'IMAGE_FORMAT' ? 'start-image-format' : 'start-container');
    this.errorState.set(null);

    try {
      const run = await send();

      this.actions++;
      this.accept(run);

      return true;
    } catch (error) {
      if (this.alive) {
        this.errorState.set({ kind, message: errorMessage(error) });

        if (error instanceof HttpErrorResponse && error.status === 409) {
          // Another maintenance holds the slot: show it.
          void this.load();
        }
      }

      return false;
    } finally {
      if (this.alive) {
        this.busyState.set(null);
      }
    }
  }

  private async drain() {
    do {
      this.pending = false;
      const actions = this.actions;

      try {
        const overview = await this.api.chapterMaintenance();

        if (!this.alive) {
          return;
        }

        this.acceptAll(overview, actions === this.actions);
        this.loadedState.set(true);
        this.loadErrorState.set('');
      } catch (error) {
        if (this.alive) {
          this.loadErrorState.set(errorMessage(error));
        }
      }
    } while (this.alive && this.pending);
  }

  /** Shows the runs of [overview]; with [clear], a kind without a run stops showing one. */
  private acceptAll(overview: ChapterMaintenanceOverview, clear = false) {
    for (const [run, target] of [
      [overview.imageFormat, this.imageFormatState],
      [overview.container, this.containerState],
    ] as const) {
      if (run) {
        this.accept(run);
      } else if (clear && this.alive) {
        target.set(null);
      }
    }
  }

  private accept(run: MaintenanceRun) {
    if (!this.alive) {
      return;
    }

    const target = run.kind === 'CONTAINER' ? this.containerState : this.imageFormatState;
    const current = target();

    if (current && (current.id === run.id ? run.revision < current.revision : run.startedAt < current.startedAt)) {
      return;
    }

    target.set(run);
    this.loadedState.set(true);
  }
}
