import type { ChapterStatus } from './chapter-status.models.js';

export interface UpcomingRelease {
  libraryId: string;
  sourceId: string;
  title: string;
  coverUrl: string | null;
  nextCheckAt: number;
}

export interface UpcomingReleaseCalendarPage {
  items: UpcomingRelease[];
}

export type UpdateDownloadState = 'DOWNLOADED' | 'QUEUED' | 'NOT_DOWNLOADED';

export interface ChapterUpdate {
  libraryId: string;
  workTitle: string;
  sourceId: string;
  mangaId: string;
  bindingRevision: number | null;
  availableAtSource: boolean;
  coverUrl: string | null;
  chapterKey: string;
  chapterId: string;
  chapterName: string;
  discoveredAt: number;
  downloadState: UpdateDownloadState;
  statuses: ChapterStatus[];
}

export interface ChapterUpdatePage {
  items: ChapterUpdate[];
  nextCursor: string | null;
}
