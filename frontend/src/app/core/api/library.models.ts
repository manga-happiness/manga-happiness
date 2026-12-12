import type { Manga } from './catalog.models.js';

export interface LibraryPageResult<T> {
  items: T[];
  hasMore: boolean;
  libraryEmpty: boolean;
  total: number;
}

export interface MigrationChoice {
  id: string;
  sourceId: string;
  sourceRevision: string;
  manga: Manga;
}

export interface MigrationResult {
  choices: MigrationChoice[];
  page: number;
  hasNextPage: boolean;
}
