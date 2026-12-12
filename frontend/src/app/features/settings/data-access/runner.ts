import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { RunnerApi } from '../../../core/api/runner-api.js';
import { HTTP1_ONLINE_IMAGES } from '../../../core/api/runner.models.js';
import type { RunnerReleases, RunnerSettings, RunnerStatus } from '../../../core/api/runner.models.js';

/**
 * Whether the Runner tab warns about [onlineImages]: above what a browser on HTTP/1.1 uses, the
 * value only helps over HTTP/2, and the source slots still limit the images there. Never blocks saving.
 */
export function warnsAboutOnlineImages(onlineImages: number | null | undefined): boolean {
  return typeof onlineImages === 'number' && onlineImages > HTTP1_ONLINE_IMAGES;
}

/** What the last action produced, as a translation key with its parameters; errors are keys too. */
export interface RunnerNotice {
  kind: 'success' | 'error';
  key: string;
  params?: Record<string, unknown>;
}

/**
 * The Runner tab of the server settings: saved settings, the process state and runner releases,
 * with one action at a time. Loads are guarded by an operation token, so an older answer never
 * replaces a newer one, and nothing is published after the owner is destroyed.
 */
@Injectable()
export class RunnerState {
  private readonly api = inject(RunnerApi);
  private readonly settingsState = signal<RunnerSettings | null>(null);
  private readonly statusState = signal<RunnerStatus | null>(null);
  private readonly busyState = signal<string | null>(null);
  private readonly noticeState = signal<RunnerNotice | null>(null);
  private readonly loadErrorState = signal('');
  private operation = 0;
  private alive = true;

  readonly settings = this.settingsState.asReadonly();
  readonly status = this.statusState.asReadonly();
  /** The action running now, or null. */
  readonly busy = this.busyState.asReadonly();
  readonly notice = this.noticeState.asReadonly();
  readonly loadError = this.loadErrorState.asReadonly();

  constructor() {
    inject(DestroyRef).onDestroy(() => (this.alive = false));
  }

  async load(): Promise<void> {
    const token = ++this.operation;

    try {
      const [settings, status] = await Promise.all([this.api.settings(), this.api.status()]);

      if (this.alive && token === this.operation) {
        this.settingsState.set(settings);
        this.statusState.set(status);
        this.loadErrorState.set('');
      }
    } catch (error) {
      if (this.alive && token === this.operation) {
        this.loadErrorState.set(errorMessage(error));
      }
    }
  }

  /** Reads the process state and releases again, keeping the settings being edited. */
  async refreshStatus(): Promise<void> {
    const token = ++this.operation;

    try {
      const status = await this.api.status();

      if (this.alive && token === this.operation) {
        this.statusState.set(status);
      }
    } catch (error) {
      if (this.alive && token === this.operation) {
        this.noticeState.set({ kind: 'error', key: errorMessage(error) });
      }
    }
  }

  applySettings(value: RunnerSettings) {
    this.settingsState.set(value);
  }

  /** Operations a restart would interrupt now, or null when the server could not tell. */
  async restartImpact(): Promise<number | null> {
    try {
      return (await this.api.restartImpact()).operations;
    } catch (error) {
      if (this.alive) {
        this.noticeState.set({ kind: 'error', key: errorMessage(error) });
      }

      return null;
    }
  }

  restart() {
    return this.run('restart', 'runner.restart.done', () => this.api.restart());
  }

  check() {
    return this.run('check', 'runner.updates.checked', async () => this.releases(await this.api.check()));
  }

  install(version: string) {
    return this.run(`install:${version}`, 'runner.updates.installed', async () => this.releases(await this.api.install(version)));
  }

  returnToPrevious() {
    return this.run('previous', 'runner.updates.previousChosen', async () => this.releases(await this.api.returnToPrevious()));
  }

  returnToBundled() {
    return this.run('bundled', 'runner.updates.bundledChosen', async () => this.releases(await this.api.returnToBundled()));
  }

  private releases(value: RunnerReleases) {
    if (this.alive) {
      this.statusState.update((current) => (current ? { ...current, releases: value } : current));
    }
  }

  private async run(action: string, success: string, operation: () => Promise<unknown>): Promise<boolean> {
    if (this.busyState()) {
      return false;
    }

    this.busyState.set(action);
    this.noticeState.set(null);

    try {
      await operation();

      if (this.alive) {
        this.noticeState.set({ kind: 'success', key: success });
      }

      await this.refreshStatus();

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
