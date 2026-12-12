import { Injectable, inject } from '@angular/core';
import type { ParamMap, Params } from '@angular/router';
import type { Manga } from '../../core/api/catalog.models.js';
import type { ChapterStatus } from '../../core/api/chapter-status.models.js';
import { AuthSession } from '../../core/auth/auth-session.js';

/** Source value meaning every eligible source: the default of a search visit. */
export const ALL_SOURCES = '';

/**
 * Search criteria kept in the URL. A source search uses `/sources/search?source=&query=&page=&filters=&nsfw=`;
 * a global search (`source` = {@link ALL_SOURCES}) keeps only `/sources/search?query=`, never per-source
 * pages, filters, the NSFW choice or results.
 */
export interface SearchUrl {
  source: string;
  query: string;
  page: number;
  filters: Record<string, unknown>;
  /** A source search's NSFW choice, only when it differs from the user's preference. */
  nsfw?: NsfwChoice;
}

/** Whether a source search hides (`hide`) or shows (`show`) NSFW results. */
export type NsfwChoice = 'hide' | 'show';

/** True when the text can run a search: blank text never reaches the API. */
export const searchable = (query: string) => query.trim().length > 0;

/** Query parameters of an executed search; only criteria travel in the URL, never results. */
export function searchQueryParams({ source, query, page, filters, nsfw }: SearchUrl): Params {
  if (source === ALL_SOURCES) {
    return { query };
  }

  return {
    source,
    query,
    ...(page > 1 ? { page } : {}),
    ...(Object.keys(filters).length ? { filters: JSON.stringify(filters) } : {}),
    ...(nsfw ? { nsfw } : {}),
  };
}

/** Executed search described by the URL, or undefined when it carries no searchable `query`. */
export function readSearchUrl(params: ParamMap): SearchUrl | undefined {
  const source = params.get('source') ?? ALL_SOURCES;
  const query = params.get('query');

  if (query === null || !searchable(query)) {
    return undefined;
  }

  if (source === ALL_SOURCES) {
    return { source, query, page: 1, filters: {} };
  }

  const page = Number(params.get('page') ?? 1);
  const nsfw = params.get('nsfw');

  return {
    source,
    query,
    page: Number.isInteger(page) && page > 0 ? page : 1,
    filters: parseFilters(params.get('filters')),
    ...(nsfw === 'hide' || nsfw === 'show' ? { nsfw } : {}),
  };
}

export const searchUrlKey = (url: SearchUrl) => JSON.stringify([url.source, url.query, url.page, url.filters, url.nsfw ?? '']);

function parseFilters(value: string | null): Record<string, unknown> {
  if (!value) {
    return {};
  }

  try {
    const parsed: unknown = JSON.parse(value);

    return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? (parsed as Record<string, unknown>) : {};
  } catch {
    return {};
  }
}

/** One source row of a global search, kept only in the in-memory return context. */
export interface SearchGroupSnapshot {
  sourceId: string;
  page: number;
  hasNext: boolean;
  items: Manga[];
  /** Rows that were pending or failed are queried again on return instead of restored. */
  settled: boolean;
  /** Index of the first visible item of the row (width independent). */
  offset: number;
}

export interface SearchSnapshot extends SearchUrl {
  statuses?: readonly ChapterStatus[];
  hideNsfw?: boolean;
  results: Manga[];
  hasNext: boolean;
  searched: boolean;
  scroll: number;
  /** Rows of a global search; empty for a source search. */
  groups: SearchGroupSnapshot[];
}

/** Navigation state key carried by the details navigation that started in the search. */
export const SEARCH_CONTEXT_STATE = 'searchContext';
/** Navigation state key carried only by the explicit contextual return to the search. */
export const RESTORE_SEARCH_STATE = 'restoreSearch';

export function navigationToken(state: unknown, key: string): string | undefined {
  if (!state || typeof state !== 'object' || !(key in state)) {
    return undefined;
  }

  const value = (state as Record<string, unknown>)[key];

  return typeof value === 'string' ? value : undefined;
}

/**
 * Temporary, in-memory search context. It is saved only when the details flow starts from the
 * search and is consumed by the explicit contextual return. Only an opaque token travels in the
 * navigation state; results never reach history state, the URL or browser storage, so a reload
 * loses the context. Any common search entry discards it.
 */
@Injectable({ providedIn: 'root' })
export class SearchContext {
  private entry: { token: string; snapshot: SearchSnapshot } | null = null;

  constructor() {
    // Results of one user never return to the next one.
    inject(AuthSession, { optional: true })?.onSessionEnd(() => this.discard());
  }

  save(snapshot: SearchSnapshot): string {
    const token = crypto.randomUUID();

    this.entry = { token, snapshot };

    return token;
  }

  isAvailable(token: string | undefined): boolean {
    return !!token && this.entry?.token === token;
  }

  /** Reads the snapshot without consuming it (the details page builds its return URL). */
  peek(token: string | undefined): SearchSnapshot | null {
    return this.isAvailable(token) && this.entry ? this.entry.snapshot : null;
  }

  /** Returns the snapshot once for the matching token; any other token discards nothing. */
  consume(token: string | undefined): SearchSnapshot | null {
    if (!this.isAvailable(token) || !this.entry) {
      return null;
    }

    const { snapshot } = this.entry;

    this.entry = null;

    return snapshot;
  }

  discard() {
    this.entry = null;
  }
}
