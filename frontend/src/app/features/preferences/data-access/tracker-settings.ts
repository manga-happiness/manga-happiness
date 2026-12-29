import { DOCUMENT } from '@angular/common';
import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { errorMessage, failureMessage, type TranslatedMessage } from '../../../core/api/api-errors.js';
import { TrackersApi } from '../../../core/api/trackers-api.js';
import type { TrackerConnection, TrackerProvider, TrackerTest } from '../../../core/api/trackers.models.js';

type Triggers = Pick<TrackerConnection, 'sendOnRead' | 'syncOnOpen' | 'librarySync'>;

/**
 * The signed-in user's tracker connections on the Preferências screen. Connecting leaves for the
 * provider's authorization page, or signs a password provider in once; testing and removal act on
 * one connection at a time, and a late answer after leaving the screen is ignored. The triggers of
 * each connection (sending after reading, synchronizing on open and the periodic synchronization of
 * the whole library) are a draft until the page's "Salvar"; reloading the list keeps the draft of the
 * connections that still exist.
 */
@Injectable()
export class TrackerSettings {
  private readonly api = inject(TrackersApi);
  private readonly document = inject(DOCUMENT);
  private readonly providersState = signal<TrackerProvider[]>([]);
  private readonly connectionsState = signal<TrackerConnection[]>([]);
  private readonly loadingState = signal(false);
  private readonly loadErrorState = signal('');
  private readonly busyState = signal<ReadonlySet<string>>(new Set());
  private readonly testsState = signal<ReadonlyMap<string, TrackerTest>>(new Map());
  private readonly errorState = signal<({ id: string } & TranslatedMessage) | null>(null);
  private readonly draftsState = signal<ReadonlyMap<string, Triggers>>(new Map());
  private readonly loadedState = signal(false);
  private alive = true;

  readonly providers = this.providersState.asReadonly();
  readonly connections = this.connectionsState.asReadonly();
  readonly loading = this.loadingState.asReadonly();
  readonly loadError = this.loadErrorState.asReadonly();
  /** Provider or connection ids with a request in flight. */
  readonly busy = this.busyState.asReadonly();
  /** Last test result of each connection. */
  readonly tests = this.testsState.asReadonly();
  /** The last failed action: the provider or connection it was about and its translated message. */
  readonly error = this.errorState.asReadonly();
  readonly loaded = this.loadedState.asReadonly();

  constructor() {
    inject(DestroyRef).onDestroy(() => (this.alive = false));
  }

  async load(): Promise<void> {
    this.loadingState.set(true);
    this.loadErrorState.set('');

    try {
      const value = await this.api.list();

      if (this.alive) {
        this.providersState.set(value.providers);
        this.connectionsState.set(value.connections);
        this.pruneDrafts();
        this.loadedState.set(true);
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

  providerName(id: string): string {
    return this.providersState().find((provider) => provider.id === id)?.name ?? id;
  }

  /** Opens the provider's authorization page; [connectionId] renews that connection. */
  async connect(provider: string, connectionId?: string): Promise<void> {
    await this.run(connectionId ?? provider, async () => {
      const { authorizationUrl } = await this.api.authorize(provider, connectionId);

      this.document.defaultView?.location.assign(authorizationUrl);
    });
  }

  /** Signs a password provider in; [connectionId] signs that connection in again. Resolves true when it worked. */
  async signIn(provider: string, username: string, password: string, connectionId?: string): Promise<boolean> {
    let signedIn = false;

    await this.run(connectionId ?? provider, async () => {
      await this.api.signIn(provider, username, password, connectionId);
      signedIn = true;
      await this.load();
    });

    return signedIn;
  }

  async test(connection: TrackerConnection): Promise<void> {
    await this.run(connection.id, async () => {
      const result = await this.api.test(connection.id);

      this.testsState.update((tests) => new Map(tests).set(connection.id, result));
      // A test may renew the credential or find it expired: show the stored state again.
      await this.load();
    });
  }

  /** The triggers shown for [connection]: its draft, or what the server keeps. */
  triggers(connection: TrackerConnection): Triggers {
    return (
      this.draftsState().get(connection.id) ?? {
        sendOnRead: connection.sendOnRead,
        syncOnOpen: connection.syncOnOpen,
        librarySync: connection.librarySync,
      }
    );
  }

  editTriggers(connection: TrackerConnection, patch: Partial<Triggers>): void {
    this.draftsState.update((drafts) => new Map(drafts).set(connection.id, { ...this.triggers(connection), ...patch }));
  }

  /** The page draft: the triggers of every connection on screen. */
  draft(): { connections: (Triggers & { id: string })[] } {
    return { connections: this.connectionsState().map((connection) => ({ id: connection.id, ...this.triggers(connection) })) };
  }

  /** The connections the page's "Salvar" confirmed; the draft starts again from them. */
  applySaved(connections: TrackerConnection[]): void {
    this.connectionsState.set(connections);
    this.draftsState.set(new Map());
  }

  async disconnect(connection: TrackerConnection): Promise<void> {
    await this.run(connection.id, async () => {
      await this.api.disconnect(connection.id);
      this.connectionsState.update((all) => all.filter((item) => item.id !== connection.id));
      this.pruneDrafts();
      this.testsState.update((tests) => {
        const next = new Map(tests);

        next.delete(connection.id);

        return next;
      });
    });
  }

  /** Drops the drafts of connections that no longer exist. */
  private pruneDrafts() {
    const ids = new Set(this.connectionsState().map((connection) => connection.id));

    this.draftsState.update((drafts) => new Map([...drafts].filter(([id]) => ids.has(id))));
  }

  private async run(id: string, action: () => Promise<void>) {
    if (this.busyState().has(id)) {
      return;
    }

    this.busyState.update((busy) => new Set(busy).add(id));
    this.errorState.set(null);

    try {
      await action();
    } catch (error) {
      if (this.alive) {
        this.errorState.set({ id, ...failureMessage(error) });
      }
    } finally {
      if (this.alive) {
        this.busyState.update((busy) => {
          const next = new Set(busy);

          next.delete(id);

          return next;
        });
      }
    }
  }
}
