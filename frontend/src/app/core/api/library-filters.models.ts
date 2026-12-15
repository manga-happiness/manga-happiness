import type { ChapterStatus } from './chapter-status.models.js';
import type { PersonalLibrarySort } from './personal-library.models.js';

export interface LibraryFilters {
  statuses: readonly ChapterStatus[];
  sort: PersonalLibrarySort;
  hideNsfw: boolean;
  serverCategoryIds: readonly string[];
  personalCategoryIds: readonly string[];
}

export type LibraryFilterSnapshot = { [Key in keyof LibraryFilters]?: LibraryFilters[Key] | null };
