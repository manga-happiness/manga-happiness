import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { CatalogApi } from '../api/catalog-api.js';
import { SourceManagementApi } from '../api/source-management-api.js';
import { errorMessage } from '../api/api-errors.js';
import type { Source } from '../api/catalog.models.js';
import type { SourceInstallation, SourceOffer, SourceOperation, SourceRepository } from '../api/source-management.models.js';
import { operationTerminal } from '../api/source-management.models.js';
import { LibraryEntries } from '../library/library-entries.js';
import { AuthSession } from '../auth/auth-session.js';

/** Installation statuses offered for selection, possibly as unavailable. */
const listedStatuses = new Set(['READY', 'PENDING']);

/** An installation as offered for selection; `available` only when the runner confirms it. */
export interface ListedSource {
  id: string;
  name: string;
  available: boolean;
}

/**
 * Cross-cutting, read-only view of repositories, offers, durable installations and lifecycle
 * operations. A source is usable only when its advertised revision matches a READY installation.
 * Refreshes are triggered explicitly or by the `source-management` SSE invalidation; concurrent
 * invalidations are coalesced without losing a change that arrives during an older request.
 */
@Injectable({ providedIn: 'root' })
export class SourceAvailability {
  private readonly catalogApi = inject(CatalogApi);
  private readonly managementApi = inject(SourceManagementApi);
  private readonly library = inject(LibraryEntries);
  private readonly auth = inject(AuthSession);

  private readonly repositoryState = signal<SourceRepository[]>([]);
  private readonly repositoriesReadyState = signal(false);
  private readonly repositoriesErrorState = signal('');
  private readonly offerState = signal<SourceOffer[]>([]);
  private readonly installationState = signal<SourceInstallation[]>([]);
  private readonly operationState = signal<SourceOperation[]>([]);
  private readonly managementReadyState = signal(false);
  private readonly managementErrorState = signal('');
  private readonly advertisedSources = signal<Source[]>([]);
  private readonly sourcesErrorState = signal('');

  readonly repositories = this.repositoryState.asReadonly();
  readonly repositoriesReady = this.repositoriesReadyState.asReadonly();
  readonly repositoriesError = this.repositoriesErrorState.asReadonly();
  readonly hasRepositories = computed(() => this.repositoriesReadyState() && this.repositoryState().length > 0);
  readonly offers = this.offerState.asReadonly();
  readonly installations = this.installationState.asReadonly();
  readonly operations = this.operationState.asReadonly();
  readonly managementReady = this.managementReadyState.asReadonly();
  readonly managementError = this.managementErrorState.asReadonly();
  readonly sourcesError = this.sourcesErrorState.asReadonly();
  /**
   * Installed sources whose advertised revision matches a READY installation. Readers use the
   * advertised source metadata for works in the server library.
   */
  readonly sources = computed(() => {
    if (!this.auth.hasRole('curator')) {
      return this.advertisedSources();
    }

    if (!this.managementReadyState()) {
      return [];
    }

    const installed = new Map(
      this.installationState()
        .filter((source) => source.status === 'READY')
        .map((source) => [source.sourceId, source.revision]),
    );

    return this.advertisedSources().filter((source) => installed.has(source.id) && installed.get(source.id) === source.sourceRevision);
  });
  /**
   * Installed sources ordered by name, known from the backend database even while the runner is
   * unreachable. The backend reports an installation the runner does not confirm (for example
   * because it is stopped) as PENDING, so both READY and PENDING are listed; only those also in
   * {@link sources} can be searched.
   */
  readonly listedSources = computed<ListedSource[]>(() => {
    if (!this.auth.hasRole('curator')) {
      return this.advertisedSources()
        .map((source) => ({ id: source.id, name: source.name, available: true }))
        .sort((a, b) => a.name.localeCompare(b.name) || a.id.localeCompare(b.id));
    }

    if (!this.managementReadyState()) {
      return [];
    }

    const available = new Set(this.sources().map((source) => source.id));

    return this.installationState()
      .filter((source) => listedStatuses.has(source.status))
      .map((source) => ({
        id: source.sourceId,
        name: source.name,
        available: available.has(source.sourceId),
      }))
      .sort((a, b) => a.name.localeCompare(b.name) || a.id.localeCompare(b.id));
  });
  /** Installed sources with a newer version offered by their repository. */
  readonly pendingUpdates = computed(() => this.installationState().filter((source) => source.updates.length > 0).length);
  /** True when an installed source is listed but cannot be used right now. */
  /** True once a confirmed query lists an installed source (READY or PENDING), with or without repositories. */
  readonly hasInstallations = computed(() => this.managementReadyState() && this.listedSources().length > 0);
  readonly someSourcesUnavailable = computed(() => this.listedSources().some((source) => !source.available));
  /** Sources with an unfinished lifecycle operation, which gates new download admissions. */
  readonly busySources = computed(
    () =>
      new Set(
        this.operationState()
          .filter((operation) => !operationTerminal(operation.phase))
          .map((operation) => operation.sourceId),
      ),
  );

  private repositoryQuery = 0;
  private sourceQuery = 0;
  private generation = 0;
  private managementRefresh: Promise<void> | undefined;
  private managementPending = false;

  constructor() {
    const stop = this.auth.onAuthorizationChange(() => {
      this.generation++;
      this.repositoryQuery++;
      this.sourceQuery++;
      this.managementRefresh = undefined;
      this.managementPending = false;
      this.repositoryState.set([]);
      this.repositoriesReadyState.set(false);
      this.repositoriesErrorState.set('');
      this.offerState.set([]);
      this.installationState.set([]);
      this.operationState.set([]);
      this.managementReadyState.set(false);
      this.managementErrorState.set('');
      this.advertisedSources.set([]);
      this.sourcesErrorState.set('');
    });

    inject(DestroyRef).onDestroy(stop);
  }

  sourceBlocked(id: string) {
    return this.busySources().has(id);
  }

  sourceReady(id: string) {
    if (!this.auth.hasRole('curator')) {
      return this.advertisedSources().some((source) => source.id === id);
    }

    return this.managementReadyState() && this.installationState().some((s) => s.sourceId === id && s.status === 'READY');
  }

  sourceName(id: string) {
    return this.sources().find((source) => source.id === id)?.name ?? id;
  }

  installationName(id: string) {
    return this.installationState().find((s) => s.sourceId === id)?.name ?? this.sourceName(id);
  }

  repositoryName(id: string) {
    return this.repositoryState().find((repository) => repository.id === id)?.name;
  }

  async reloadRepositories() {
    const query = ++this.repositoryQuery;

    try {
      const repositories = await this.managementApi.repositories();

      if (query === this.repositoryQuery) {
        this.repositoryState.set(repositories);
        this.repositoriesReadyState.set(true);
        this.repositoriesErrorState.set('');
      }

      return repositories;
    } catch (error) {
      if (query === this.repositoryQuery) {
        this.repositoriesErrorState.set(errorMessage(error));
      }

      throw error;
    }
  }

  async reloadSources() {
    const query = ++this.sourceQuery;

    try {
      const sources = await this.catalogApi.sources();

      if (query === this.sourceQuery) {
        this.advertisedSources.set(sources);
        this.sourcesErrorState.set('');
      }
    } catch (error) {
      if (query === this.sourceQuery) {
        this.sourcesErrorState.set(errorMessage(error));
      }
    }
  }

  /** Asks again for installations and runner sources, e.g. after the runner came back. */
  async retrySources() {
    await this.reloadSourceManagement();
    await this.reloadSources();
  }

  /** Coalesces concurrent invalidations into at most one extra pass after the running one. */
  reloadSourceManagement(): Promise<void> {
    if (!this.auth.hasRole('curator')) {
      return Promise.resolve();
    }

    this.managementPending = true;
    this.managementRefresh ??= this.drainSourceManagement(this.generation);

    return this.managementRefresh;
  }

  private async drainSourceManagement(generation: number) {
    while (generation === this.generation && this.managementPending) {
      this.managementPending = false;

      try {
        // Curators see installed sources and operations; repositories and offers are administration.
        const administrator = this.auth.hasRole('admin');
        const [installations, operations, offers] = await Promise.all([
          this.managementApi.installations(),
          this.managementApi.operations(),
          administrator ? this.managementApi.catalog() : Promise.resolve([]),
          administrator ? this.reloadRepositories() : Promise.resolve([]),
        ]);

        if (generation !== this.generation) {
          return;
        }

        const revisions = (values: SourceInstallation[]) => JSON.stringify(values.map((s) => [s.sourceId, s.revision, s.status]));
        const changed = revisions(installations) !== revisions(this.installationState());

        this.offerState.set(offers);
        this.installationState.set(installations);
        this.operationState.set(operations);
        this.managementReadyState.set(true);
        this.managementErrorState.set('');

        if (changed) {
          await Promise.all([this.reloadSources(), this.library.reload()]);
        }
      } catch (error) {
        if (generation === this.generation) {
          this.managementErrorState.set(errorMessage(error));
        }
      }
    }

    if (generation === this.generation) {
      this.managementRefresh = undefined;
    }
  }
}
