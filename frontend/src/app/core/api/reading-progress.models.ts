// Public reading-progress contracts of the Kotlin application API. Progress belongs to the signed-in
// user and to the chapter identity, never to a download job or a reading session.
import type { ChapterIdentity } from './reader.models.js';

export type ReadingState = 'reading' | 'read' | 'unread';

/** The screen last displayed: its first image's source page and split part, and that image's index. */
export interface ReadingPosition {
  sourcePage: number;
  part: number;
  imageIndex: number;
}

export interface ChapterProgress extends ChapterIdentity {
  state: ReadingState;
  /** Only while reading. */
  position: ReadingPosition | null;
  revision: number;
  updatedAt: number;
}

export interface NextChapter extends ChapterIdentity {
  name: string;
  number: string | null;
}

/** The action shown before a work's chapter list. */
export interface NextReading {
  kind: 'start' | 'continue' | 'upToDate' | 'unavailable';
  chapter: NextChapter | null;
  position: ReadingPosition | null;
}

/** A library work's reading summary for the signed-in user. */
export interface LibraryReading {
  next: NextReading;
  /** Listed chapters not read. */
  unread: number;
}

export interface WorkProgress {
  chapters: ChapterProgress[];
  next: NextReading;
}

/** A write answer: the progress now stored, or null when the chapter has none. */
export interface ProgressWrite {
  progress: ChapterProgress | null;
}

/** Body of `409 PROGRESS_CONFLICT`: the save was based on another revision. */
export interface ProgressConflict {
  code: 'PROGRESS_CONFLICT';
  progress: ChapterProgress | null;
}
