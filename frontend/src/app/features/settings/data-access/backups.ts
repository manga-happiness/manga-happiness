import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { BackupsApi } from '../../../core/api/backups-api.js';
import type { BackupOverview } from '../../../core/api/backups.models.js';

/** What the last action produced, as a translation key; errors are keys too. */
export interface BackupNotice {
  kind: 'success' | 'error';
  key: string;
}

/**
 * The Backup tab of the server settings: the overview from the server and one action at a time.
 * Loads are guarded by an operation token, so an older answer never replaces a newer one.
 */
@Injectable()
export class BackupsState {
  private readonly api = inject(BackupsApi);
  private readonly overviewState = signal<BackupOverview | null>(null);
  private readonly busyState = signal<string | null>(null);
  private readonly noticeState = signal<BackupNotice | null>(null);
  private readonly loadErrorState = signal('');
  private operation = 0;
  private alive = true;

  readonly overview = this.overviewState.asReadonly();
  /** The action running now, or null. */
  readonly busy = this.busyState.asReadonly();
  readonly notice = this.noticeState.asReadonly();
  readonly loadError = this.loadErrorState.asReadonly();
  readonly groups = computed(() => this.overviewState()?.groups ?? []);

  constructor() {
    inject(DestroyRef).onDestroy(() => (this.alive = false));
  }

  async load(): Promise<void> {
    const token = ++this.operation;

    try {
      const value = await this.api.overview();

      if (this.alive && token === this.operation) {
        this.overviewState.set(value);
        this.loadErrorState.set('');
      }
    } catch (error) {
      if (this.alive && token === this.operation) {
        this.loadErrorState.set(errorMessage(error));
      }
    }
  }

  /** Creates a manual backup with its own optional [password], used for this file only. */
  create(groups: string[], password: string | null) {
    return this.run('create', 'backups.created', () => this.api.create(groups, password));
  }

  applySettings(settings: BackupOverview['settings'], passwordSet: boolean) {
    this.operation++;
    this.overviewState.update((current) => current && { ...current, settings, passwordSet });
  }

  remove(id: string) {
    return this.run(`remove:${id}`, 'backups.list.removed', () => this.api.remove(id));
  }

  downloadUrl(id: string) {
    return this.api.downloadUrl(id);
  }

  private async run(action: string, success: string, operation: () => Promise<unknown>): Promise<boolean> {
    if (this.busyState()) {
      return false;
    }

    this.busyState.set(action);
    this.noticeState.set(null);

    try {
      await operation();

      if (this.alive && success) {
        this.noticeState.set({ kind: 'success', key: success });
      }

      await this.load();

      return true;
    } catch (error) {
      if (this.alive) {
        this.noticeState.set({ kind: 'error', key: errorMessage(error) });
      }

      return false;
    } finally {
      if (this.alive) {
        this.busyState.set(null);
      }
    }
  }
}
