import { DOCUMENT } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { CatalogApi } from '../../../core/api/catalog-api.js';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { Definition, Manga } from '../../../core/api/catalog.models.js';
import type { ChapterStatus } from '../../../core/api/chapter-status.models.js';
import { LibraryApi } from '../../../core/api/library-api.js';
import { savedMangaRoute } from '../../../core/library/manga-route.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { catalogMangaRoute } from '../catalog-route.js';
import { ALL_SOURCES, SEARCH_CONTEXT_STATE, SearchContext, searchQueryParams, searchUrlKey, searchable } from '../search-context.js';
import type { NsfwChoice, SearchGroupSnapshot, SearchSnapshot, SearchUrl } from '../search-context.js';

export interface SearchVisit {
  /** Explicit `source` query parameter of the new URL. */
  source?: string | null;
  /** Snapshot consumed from the contextual return of the details flow. */
  restore?: SearchSnapshot | null;
  /** Executed search described by the URL; it runs again unless a snapshot is restored. */
  url?: SearchUrl | undefined;
}

/** Public state of one source row in a global search. */
export interface SearchGroup {
  sourceId: string;
  name: string;
  page: number;
  hasNext: boolean;
  items: Manga[];
  pending: boolean;
  /** Translation key of the last failure, or '' when the row has no error. */
  error: string;
  /** Public error code of the last failure, used to offer recovery entries. */
  errorCode: string;
  /** For `SERVER_BLOCKED`: when the source's pause of verifications ends (epoch milliseconds). */
  pausedUntil?: number | null;
  /** True once the row received at least one answer for the current search. */
  answered: boolean;
  /** Index of the first visible item of the row (width independent). */
  offset: number;
}

/** Private per-row request bookkeeping; never exposed as state. */
interface GroupRequest {
  token: number;
  reads: AbortController;
  requestId: string;
}

function pausedUntil(error: unknown): number | null {
  const body: unknown = error instanceof HttpErrorResponse ? error.error : null;

  return body && typeof body === 'object' && 'pausedUntil' in body && typeof body.pausedUntil === 'number' ? body.pausedUntil : null;
}

function errorCode(error: unknown): string {
  if (error instanceof HttpErrorResponse) {
    const body: unknown = error.error;

    if (body && typeof body === 'object' && 'code' in body && typeof body.code === 'string') {
      return body.code;
    }
  }

  return '';
}

/**
 * State and coordination of one search screen, provided by the page. Every visit and every
 * request has a token: only the current token may publish results, errors or finish loading,
 * including two consecutive requests for the same source. A global search keeps one row per
 * source, each with its own token, abort signal and end-to-end cancellable request.
 */
@Injectable()
export class CatalogSearch {
  private readonly api = inject(CatalogApi);
  private readonly library = inject(LibraryApi);
  private readonly availability = inject(SourceAvailability);
  private readonly context = inject(SearchContext);
  private readonly router = inject(Router);
  private readonly view = inject(DOCUMENT).defaultView;

  private readonly selectedSource = signal(ALL_SOURCES);
  private readonly queryState = signal('');
  private readonly filtersState = signal<Definition[]>([]);
  private readonly filterValuesState = signal<Record<string, unknown>>({});
  private readonly filterErrorState = signal(false);
  private readonly resultsState = signal<Manga[]>([]);
  readonly statuses = signal<readonly ChapterStatus[]>([]);
  private readonly hideNsfwState = signal(true);
  /** Whether results whose effective classification is NSFW are hidden; only the shown page is filtered. */
  readonly hideNsfw = this.hideNsfwState.asReadonly();
  private readonly pageState = signal(1);
  private readonly hasNextState = signal(false);
  private readonly searchedState = signal(false);
  private readonly busyState = signal(false);
  private readonly searchPendingState = signal(false);
  private readonly errorState = signal('');
  private readonly updatedState = signal(false);
  private readonly groupState = signal<Record<string, Omit<SearchGroup, 'name'>>>({});

  /** Selected source; {@link ALL_SOURCES} (the default) searches every eligible source. */
  readonly source = this.selectedSource.asReadonly();
  readonly global = computed(() => this.selectedSource() === ALL_SOURCES);
  readonly query = this.queryState.asReadonly();
  readonly canSearch = computed(() => searchable(this.queryState()));
  readonly filters = this.filtersState.asReadonly();
  readonly filterValues = this.filterValuesState.asReadonly();
  readonly filterError = this.filterErrorState.asReadonly();
  readonly results = this.resultsState.asReadonly();
  readonly page = this.pageState.asReadonly();
  readonly hasNext = this.hasNextState.asReadonly();
  readonly searched = this.searchedState.asReadonly();
  readonly busy = this.busyState.asReadonly();
  readonly searchPending = this.searchPendingState.asReadonly();
  readonly error = this.errorState.asReadonly();
  readonly updated = this.updatedState.asReadonly();
  /**
   * Sources a picker may search (null outside a picker). A picker is the search embedded in a
   * dialog: it never publishes its criteria in the URL and searches only these sources.
   */
  private readonly pickerSources = signal<ReadonlySet<string> | null>(null);
  /** Whether this search is embedded in a dialog to pick a work instead of opening it. */
  readonly picker = computed(() => this.pickerSources() !== null);
  /** Available sources this search may query: every one, or only the picker's. */
  readonly sources = computed(() => {
    const allowed = this.pickerSources();

    return allowed ? this.availability.sources().filter((source) => allowed.has(source.id)) : this.availability.sources();
  });
  /** Listed sources (available or waiting) this search offers in its source choice. */
  readonly listedSources = computed(() => {
    const allowed = this.pickerSources();

    return allowed ? this.availability.listedSources().filter((source) => allowed.has(source.id)) : this.availability.listedSources();
  });
  /** Global rows ordered by source name, then by identifier, whatever order they answered in. */
  readonly groups = computed<SearchGroup[]>(() => {
    const names = new Map(this.sources().map((source) => [source.id, source.name]));

    return Object.values(this.groupState())
      .map((group) => ({ ...group, name: names.get(group.sourceId) ?? group.sourceId }))
      .sort((a, b) => a.name.localeCompare(b.name) || a.sourceId.localeCompare(b.sourceId));
  });

  private operation = 0;
  private filterRequest = 0;
  private groupToken = 0;
  private loadedSource: string | undefined;
  private reads: AbortController | undefined;
  private readsRequestId: string | undefined;
  private filterReads: AbortController | undefined;
  private groupRequests = new Map<string, GroupRequest>();
  /** Query of the executed global search; rows page and retry with it, not the edited text. */
  private globalQuery = '';
  /** Key of the search URL this visit published, so its own navigation is not a new visit. */
  private appliedUrl: string | undefined;

  constructor() {
    inject(DestroyRef).onDestroy(() => this.invalidate());
  }

  /** Hides or shows NSFW results of the loaded pages; no source is queried again. */
  setHideNsfw(hide: boolean) {
    this.hideNsfwState.set(hide);

    if (!this.global() && this.searchedState() && searchable(this.queryState())) {
      this.publishUrl(this.sourceUrl(this.source(), this.queryState(), this.pageState()));
    }
  }

  /** A shareable source search uses the URL to opt into showing NSFW works. */
  private sourceUrl(source: string, query: string, page: number): SearchUrl {
    const nsfw: NsfwChoice | undefined = this.hideNsfwState() ? undefined : 'show';

    return { source, query, page, filters: this.filterValuesState(), ...(nsfw ? { nsfw } : {}) };
  }

  /**
   * Turns this search into a picker limited to [sources]: the URL is left as it is and every later
   * search queries only those sources.
   */
  usePicker(sources: readonly string[]) {
    this.pickerSources.set(new Set(sources));
  }

  /** True when the URL describes the search this visit already shows. */
  ownsUrl(url: SearchUrl | undefined) {
    return !!url && searchUrlKey(url) === this.appliedUrl;
  }

  /**
   * Starts a new visit: everything from earlier visits is dropped unless a snapshot is restored.
   * A search described by the URL (reload, history or shared link) is executed again.
   */
  startVisit({ source, restore, url }: SearchVisit = {}) {
    this.invalidate();
    this.filterRequest++;
    this.filterReads?.abort();
    const criteria = restore ?? url;

    this.queryState.set(criteria?.query ?? '');
    this.filterValuesState.set(criteria?.filters ?? {});
    this.filtersState.set([]);
    this.filterErrorState.set(false);
    this.resultsState.set(restore?.results ?? []);
    this.statuses.set(restore?.statuses ?? []);
    const nsfw = restore?.hideNsfw ?? (url?.nsfw ? url.nsfw === 'hide' : undefined);

    this.hideNsfwState.set(nsfw ?? true);
    this.pageState.set(criteria?.page ?? 1);
    this.hasNextState.set(restore?.hasNext ?? false);
    this.searchedState.set(restore?.searched ?? false);
    this.errorState.set('');
    this.updatedState.set(false);
    this.groupState.set({});
    this.globalQuery = criteria?.query ?? '';
    this.selectedSource.set(criteria?.source ?? source ?? ALL_SOURCES);
    this.loadedSource = undefined;
    this.appliedUrl = criteria ? searchUrlKey(criteria) : undefined;

    if (!criteria) {
      this.sourceChanged(this.selectedSource());

      return;
    }

    this.loadedSource = criteria.source;

    if (criteria.source !== ALL_SOURCES) {
      void this.loadFilters(criteria.source);

      if (!restore) {
        void this.search(criteria.page);
      }

      return;
    }

    if (restore) {
      this.restoreGroups(restore.groups);
    } else {
      void this.search(1);
    }
  }

  /** Called when the selected source changes. Switching modes drops the previous results. */
  sourceChanged(id: string) {
    if (id === this.loadedSource) {
      return;
    }

    this.loadedSource = id;
    this.invalidate();
    this.resultsState.set([]);
    this.groupState.set({});
    this.searchedState.set(false);
    this.filterValuesState.set({});
    this.filtersState.set([]);
    this.filterErrorState.set(false);

    if (id !== ALL_SOURCES) {
      void this.loadFilters(id);
    }
  }

  selectSource(id: string) {
    this.selectedSource.set(id);
  }

  setQuery(value: string) {
    this.queryState.set(value);
  }

  setFilter(id: string, value: unknown) {
    this.filterValuesState.update((values) => ({ ...values, [id]: value }));
  }

  async loadFilters(id: string) {
    if (id === ALL_SOURCES) {
      return;
    }

    const request = ++this.filterRequest;

    this.filterReads?.abort();
    const reads = (this.filterReads = new AbortController());

    this.filterErrorState.set(false);
    this.filtersState.set([]);

    try {
      const filters = await this.api.filters(id, reads.signal);

      if (request === this.filterRequest && id === this.source()) {
        this.filtersState.set(filters);
      }
    } catch {
      if (request === this.filterRequest && id === this.source()) {
        this.filterErrorState.set(true);
      }
    }
  }

  /** Runs the current criteria: one source on the given page, or every source on page 1. */
  async search(page: number, forceRefresh = false) {
    const query = this.queryState();

    if (!searchable(query)) {
      return;
    }

    if (this.global()) {
      return this.searchAll(query, forceRefresh);
    }

    const source = this.source();
    const { token, signal } = this.begin();
    const requestId = crypto.randomUUID();

    // Only while its answer is pending: a search that answered, even with an error, may have left an
    // operation waiting for a person, and cancelling it would end that verification.
    this.readsRequestId = requestId;
    this.searchPendingState.set(true);

    try {
      const result = await this.api.search(source, query, page, this.filterValuesState(), forceRefresh, signal, requestId);

      if (!this.current(token)) {
        return;
      }

      this.resultsState.set(result.items);
      this.pageState.set(result.page);
      this.hasNextState.set(result.hasNextPage);
      this.searchedState.set(true);
      this.updatedState.set(forceRefresh);
      this.publishUrl(this.sourceUrl(source, query, result.page));
    } catch (error) {
      if (this.current(token)) {
        this.errorState.set(errorMessage(error));
      }
    } finally {
      if (this.current(token)) {
        this.readsRequestId = undefined;
        this.finish();
      }
    }
  }

  /**
   * Changes the page of one global row; only that source is queried. `atEnd` shows the last
   * items of the new page (paging back from the start of the next one).
   */
  groupPage(sourceId: string, page: number, atEnd = false) {
    const group = this.groupState()[sourceId];

    if (!group || page < 1 || (page > group.page && !group.hasNext)) {
      return;
    }

    void this.loadGroup(sourceId, page, false, atEnd);
  }

  /** Repeats the current page of one row (after a failure, or ignoring the cache). */
  retryGroup(sourceId: string, forceRefresh = false) {
    const group = this.groupState()[sourceId];

    if (group) {
      void this.loadGroup(sourceId, group.page, forceRefresh);
    }
  }

  /** Repeats the current page of every row ignoring the cache, each independently. */
  refreshGroups() {
    for (const group of Object.values(this.groupState())) {
      void this.loadGroup(group.sourceId, group.page, true);
    }
  }

  /** Shows a row's items from `offset` on; also remembered for the contextual return. */
  setGroupOffset(sourceId: string, offset: number) {
    const group = this.groupState()[sourceId];

    if (group && offset >= 0 && offset !== group.offset) {
      this.patchGroup(sourceId, { offset });
    }
  }

  /** Opens the dedicated page: the canonical library route when saved, the catalog route otherwise. */
  async open(manga: Manga) {
    const { token, signal } = this.begin(false);

    try {
      const saved = await this.library.findBinding(manga.sourceId, manga.id, signal);

      if (!this.current(token)) {
        return;
      }

      await this.navigate(saved ? savedMangaRoute(saved) : catalogMangaRoute(manga.sourceId, manga.id), token);
    } catch (error) {
      if (this.current(token)) {
        this.errorState.set(errorMessage(error));
      }
    } finally {
      if (this.current(token)) {
        this.finish();
      }
    }
  }

  snapshot(): SearchSnapshot {
    const global = this.global();
    const nsfw = global ? undefined : this.sourceUrl(this.source(), this.queryState(), this.pageState()).nsfw;

    return {
      ...(nsfw ? { nsfw } : {}),
      source: this.source(),
      query: global ? this.globalQuery : this.queryState(),
      filters: global ? {} : this.filterValuesState(),
      page: global ? 1 : this.pageState(),
      results: this.resultsState(),
      statuses: this.statuses(),
      hideNsfw: this.hideNsfwState(),
      hasNext: this.hasNextState(),
      searched: this.searchedState(),
      scroll: this.view?.scrollY ?? 0,
      groups: Object.values(this.groupState()).map((group): SearchGroupSnapshot => ({
        sourceId: group.sourceId,
        page: group.page,
        hasNext: group.hasNext,
        items: group.items,
        settled: group.answered && !group.pending && !group.error,
        offset: group.offset,
      })),
    };
  }

  private searchAll(query: string, forceRefresh: boolean) {
    this.invalidate();
    this.globalQuery = query;
    const sources = this.sources();

    this.groupState.set(
      Object.fromEntries(
        sources.map((source) => [
          source.id,
          {
            sourceId: source.id,
            page: 1,
            hasNext: false,
            items: [],
            pending: true,
            error: '',
            errorCode: '',
            answered: false,
            offset: 0,
          },
        ]),
      ),
    );
    this.searchedState.set(true);
    this.publishUrl({ source: ALL_SOURCES, query, page: 1, filters: {} });

    for (const source of sources) {
      void this.loadGroup(source.id, 1, forceRefresh);
    }
  }

  private restoreGroups(groups: SearchGroupSnapshot[]) {
    this.groupState.set(
      Object.fromEntries(
        groups.map((group) => [
          group.sourceId,
          {
            sourceId: group.sourceId,
            page: group.page,
            hasNext: group.hasNext,
            items: group.items,
            pending: !group.settled,
            error: '',
            errorCode: '',
            answered: group.settled,
            offset: group.offset,
          },
        ]),
      ),
    );
    this.searchedState.set(true);

    for (const group of groups) {
      if (!group.settled) {
        void this.loadGroup(group.sourceId, group.page);
      }
    }
  }

  /** Queries one row. Its previous request is cancelled and can no longer publish. */
  private async loadGroup(sourceId: string, page: number, forceRefresh = false, atEnd = false) {
    if (!this.groupState()[sourceId]) {
      return;
    }

    this.cancelGroup(sourceId);
    const request: GroupRequest = {
      token: ++this.groupToken,
      reads: new AbortController(),
      requestId: crypto.randomUUID(),
    };

    this.groupRequests.set(sourceId, request);
    const live = () => this.groupRequests.get(sourceId) === request;

    this.patchGroup(sourceId, { pending: true, error: '', errorCode: '' });

    try {
      const result = await this.api.search(sourceId, this.globalQuery, page, {}, forceRefresh, request.reads.signal, request.requestId);

      if (!live()) {
        return;
      }

      this.groupRequests.delete(sourceId);
      this.patchGroup(sourceId, {
        items: result.items,
        page: result.page,
        hasNext: result.hasNextPage,
        pending: false,
        answered: true,
        // A new page starts at the beginning of the row, or at its end when paging back.
        offset: atEnd ? Math.max(result.items.length - 1, 0) : page === this.groupState()[sourceId]?.page ? this.offsetOf(sourceId) : 0,
      });
    } catch (error) {
      if (!live()) {
        return;
      }

      this.groupRequests.delete(sourceId);
      this.patchGroup(sourceId, {
        pending: false,
        errorCode: errorCode(error),
        error: errorMessage(error),
        pausedUntil: pausedUntil(error),
      });
    }
  }

  private offsetOf(sourceId: string) {
    return this.groupState()[sourceId]?.offset ?? 0;
  }

  private patchGroup(sourceId: string, patch: Partial<Omit<SearchGroup, 'name' | 'sourceId'>>) {
    this.groupState.update((groups) => {
      const current = groups[sourceId];

      return current ? { ...groups, [sourceId]: { ...current, ...patch } } : groups;
    });
  }

  /** Aborts a row's pending request locally and in the runner; its late answer is ignored. */
  private cancelGroup(sourceId: string) {
    const pending = this.groupRequests.get(sourceId);

    if (!pending) {
      return;
    }

    this.groupRequests.delete(sourceId);
    pending.reads.abort();
    this.cancelRemote(pending.requestId);
  }

  private cancelRemote(requestId: string) {
    void this.api.cancelSearch(requestId).catch(() => {});
  }

  /** Keeps the executed search in the URL so a reload or a return shows it again. */
  private publishUrl(url: SearchUrl) {
    const key = searchUrlKey(url);

    if (key === this.appliedUrl || this.picker()) {
      return;
    }

    this.appliedUrl = key;
    void this.router.navigate(['/sources/search'], { queryParams: searchQueryParams(url) });
  }

  private async navigate(url: string, token: number) {
    const contextToken = this.context.save(this.snapshot());

    if (!this.current(token)) {
      return;
    }

    await this.router.navigateByUrl(url, {
      state: { [SEARCH_CONTEXT_STATE]: contextToken },
    });
  }

  private begin(clearUpdated = true) {
    this.invalidate(false);
    const token = this.operation;
    const reads = (this.reads = new AbortController());

    this.busyState.set(true);
    this.errorState.set('');

    if (clearUpdated) {
      this.updatedState.set(false);
    }

    return { token, signal: reads.signal };
  }

  private current(token: number) {
    return token === this.operation;
  }

  private finish() {
    this.busyState.set(false);
    this.searchPendingState.set(false);
  }

  /**
   * Invalidates the running operation; its late success, error or completion is ignored. Pending
   * searches are also cancelled in the runner. Global rows are dropped unless only the single
   * operation (opening details) is replaced.
   */
  private invalidate(rows = true) {
    this.operation++;
    this.reads?.abort();
    this.reads = undefined;

    if (this.readsRequestId) {
      this.cancelRemote(this.readsRequestId);
    }

    this.readsRequestId = undefined;

    if (rows) {
      for (const sourceId of [...this.groupRequests.keys()]) {
        this.cancelGroup(sourceId);
      }

      this.groupToken++;
    }

    this.finish();
  }
}
