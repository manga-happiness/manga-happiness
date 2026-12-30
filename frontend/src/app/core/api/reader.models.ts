// Public reader contracts of the Kotlin application API. A chapter is identified by source, work and
// chapter ids; download jobs never appear here.
import type { ChapterProgress } from './reading-progress.models.js';

export type ReaderDisplayMode = 'vertical' | 'paged';
export type ReaderMode = 'automatic' | ReaderDisplayMode;
export type ReaderDirection = 'ltr' | 'rtl';
export type ReaderFit = 'width' | 'screen';
export type ReaderOrigin = 'downloaded' | 'online';

/** One complete reader option set, as saved on the server. */
export interface ReaderOptions {
  mode: ReaderMode;
  direction: ReaderDirection;
  doublePage: boolean;
  /** 1-based over images in reading order, including split parts. */
  doublePageStart: number;
  fit: ReaderFit;
}

/** Automatic mode, Japanese direction, single page from image 1, fit to screen. */
export const DEFAULT_READER_OPTIONS: ReaderOptions = {
  mode: 'automatic',
  direction: 'rtl',
  doublePage: false,
  doublePageStart: 1,
  fit: 'screen',
};

export interface EffectiveReaderPreferences extends ReaderOptions {
  customized: boolean;
}

export interface ChapterIdentity {
  sourceId: string;
  mangaId: string;
  chapterId: string;
}

export interface ReaderChapterRef extends ChapterIdentity {
  name: string;
  number: string | null;
  origin: ReaderOrigin | null;
  unavailableReason: string | null;
}

export interface ReaderImage {
  index: number;
  sourcePage: number;
  part: number;
  width: number | null;
  height: number | null;
  contentType: string | null;
}

export interface ReaderChapter {
  origin: ReaderOrigin;
  readingId: string;
  chapter: ReaderChapterRef;
  work: { title: string; libraryId: string | null };
  images: ReaderImage[];
  previous: ReaderChapterRef | null;
  next: ReaderChapterRef | null;
  /** The signed-in user's own progress in this chapter, null when it was never opened. */
  progress?: ChapterProgress | null;
  /** Public HTTP(S) address of this chapter's discussion on the source site, when known. */
  commentsUrl?: string | null;
  /** Online images transferred at the same time, set by administrators; absent for downloaded chapters. */
  onlineConcurrency?: number | null;
}

/** The only intervention data a reader receives. */
export interface ReaderVerification {
  verificationId: string;
  state: string;
  expiresAt: number | null;
  /** Why the verification ended, once its state is terminal. */
  endReason?: string | null;
}

/** Body of a reader error: `CHAPTER_UNAVAILABLE` (with a reason), `READING_EXPIRED`, `VERIFICATION_REQUIRED`... */
export interface ReaderErrorBody {
  code: string;
  reason?: string | null;
  verification?: ReaderVerification | null;
  /** For `SOURCE_LIMITED`: when the site accepts another attempt (epoch milliseconds). */
  pausedUntil?: number | null;
}
