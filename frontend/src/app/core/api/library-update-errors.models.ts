import type { ChapterStatus } from './chapter-status.models.js';

/** One library work whose latest chapter check failed and that was not updated since. */
export interface UpdateError {
  libraryId: string;
  title: string;
  /** Source segment of the work's page. */
  sourceId: string;
  coverUrl: string | null;
  /** Public code of the failure. */
  code: string;
  /** The status of an HTTP failure, when the source reported one. */
  httpStatus: number | null;
  failedAt: number;
  /** Whether the work can be checked now; false without a linked source. */
  retryable: boolean;
}

/** How many listed works failed for one reason, the ones not loaded yet included. */
export interface UpdateErrorGroup {
  code: string;
  httpStatus: number | null;
  count: number;
}

export interface UpdateErrorsPage {
  groups: UpdateErrorGroup[];
  /** Works that pass the filters. */
  total: number;
  /** Works only the NSFW filter left out. */
  hiddenNsfw: number;
  /** Whether a chapter check is in progress. */
  running: boolean;
  /** When the newest failure the answer knows happened; the cleanup keeps later ones. */
  asOf: number;
  items: UpdateError[];
  next: string | null;
}

/** The filters of the page, which its bulk actions follow. */
export interface UpdateErrorsFilter {
  statuses: readonly ChapterStatus[];
  hideNsfw: boolean;
}
