import type { ChapterIdentity } from './reader.models.js';
import type { ReadingPosition, ReadingState } from './reading-progress.models.js';

export interface ReadingHistoryEntry extends ChapterIdentity {
  libraryId: string;
  title: string;
  coverUrl: string | null;
  chapterName: string | null;
  chapterNumber: string | null;
  readAt: number;
  state: ReadingState;
  position: ReadingPosition | null;
  readable: boolean;
}

export interface ReadingHistoryPage {
  entries: ReadingHistoryEntry[];
  nextCursor: string | null;
}
