import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { TrackerClientsApi } from '../../../core/api/tracker-clients-api.js';
import type { TrackerClient, TrackerTest } from '../../../core/api/trackers.models.js';

/** What the last action on one provider client produced, as translation keys. */
export interface ClientNotice {
  kind: 'test' | 'error';
  key: string;
}

/**
 * The tracker clients section of the server settings. Every action is about one provider at a
 * time; the secret typed by the administrator is sent once and never read back.
 */
@Injectable()
export class TrackerClients {
  private readonly api = inject(TrackerClientsApi);
  private readonly clientsState = signal<TrackerClient[]>([]);
  private readonly publicUrlState = signal<string | null>(null);
  private readonly loadingState = signal(false);
  private readonly loadErrorState = signal('');
  private readonly loadedState = signal(false);
  private readonly busyState = signal<ReadonlySet<string>>(new Set());
  private readonly noticesState = signal<ReadonlyMap<string, ClientNotice>>(new Map());
  private alive = true;

  readonly clients = this.clientsState.asReadonly();
  /** The public address this server is configured with, when it has a valid one. */
  readonly publicUrl = this.publicUrlState.asReadonly();
  readonly loaded = this.loadedState.asReadonly();
  readonly loading = this.loadingState.asReadonly();
  readonly loadError = this.loadErrorState.asReadonly();
  readonly busy = this.busyState.asReadonly();
  readonly notices = this.noticesState.asReadonly();

  constructor() {
    inject(DestroyRef).onDestroy(() => (this.alive = false));
  }

  async load(): Promise<void> {
    this.loadingState.set(true);
    this.loadErrorState.set('');

    try {
      const value = await this.api.list();

      if (this.alive) {
        this.applyClients(value.clients);
        this.loadedState.set(true);
        this.publicUrlState.set(value.publicUrl);
      }
    } catch (error) {
      if (this.alive) {
        this.loadErrorState.set(errorMessage(error));
      }
    } finally {
      if (this.alive) {
        this.loadingState.set(false);
      }
    }
  }

  applyClients(clients: TrackerClient[]) {
    this.clientsState.set(clients);
    this.noticesState.set(new Map());
  }

  /** Tests the values in the form before they are saved; an empty secret uses the saved one. */
  async test(provider: string, clientId: string, secret: string): Promise<boolean> {
    return this.run(provider, async () => {
      const result: TrackerTest = await this.api.test(provider, clientId.trim(), secret.trim() || null);

      this.notice(provider, { kind: 'test', key: `trackerClients.test.${result.result}` });
    });
  }

  private notice(provider: string, notice: ClientNotice) {
    this.noticesState.update((all) => new Map(all).set(provider, notice));
  }

  private async run(provider: string, action: () => Promise<void>): Promise<boolean> {
    if (this.busyState().has(provider)) {
      return false;
    }

    this.busyState.update((busy) => new Set(busy).add(provider));
    this.noticesState.update((all) => {
      const next = new Map(all);

      next.delete(provider);

      return next;
    });

    try {
      await action();

      return true;
    } catch (error) {
      if (this.alive) {
        this.notice(provider, { kind: 'error', key: errorMessage(error) });
      }

      return false;
    } finally {
      if (this.alive) {
        this.busyState.update((busy) => {
          const next = new Set(busy);

          next.delete(provider);

          return next;
        });
      }
    }
  }
}
