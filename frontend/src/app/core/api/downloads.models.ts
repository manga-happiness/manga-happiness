import type { ImageConversionFormat, ImageSourceFormat } from './automation.models.js';

export type JobStatus =
  | 'QUEUED'
  | 'FETCHING_PAGES'
  | 'DOWNLOADING'
  | 'WAITING_FOR_HUMAN'
  | 'PAUSED'
  | 'PROCESSING'
  | 'COMPLETED'
  | 'COMPLETED_WITH_WARNING'
  | 'FAILED'
  | 'CANCELLED';

/** `redo` replaces a failed or cancelled job with a new one for the same chapter. */
export type JobAction = 'pause' | 'resume' | 'cancel' | 'retry' | 'redo';

/** Imported and restored chapters are downloaded chapters, never jobs. */
export type JobOrigin = 'MANUAL' | 'AUTOMATIC' | 'READAHEAD';

/** Every origin a job can have, in the order the downloads list offers them. */
export const JOB_ORIGINS: readonly JobOrigin[] = ['MANUAL', 'AUTOMATIC', 'READAHEAD'];

export interface Job {
  /** Whether a person requested the job or the automatic download admitted it. */
  origin?: JobOrigin;
  /** Whether the job's work is NSFW: its library work's effective value, otherwise its installed source's. */
  nsfw?: boolean;
  libraryId?: string | null;
  librarySourceId?: string | null;
  inLibrary?: boolean;
  id: string;
  sourceId: string;
  mangaId: string;
  chapterId: string;
  mangaTitle: string;
  chapterName: string;
  mangaUrl: string | null;
  chapterUrl: string | null;
  coverUrl: string | null;
  status: JobStatus;
  completedPages: number;
  sourcePageCount: number;
  outputFileCount: number;
  errorCode: string | null;
  /** When the site accepts another attempt, while the job waits for it (epoch milliseconds). */
  waitsUntil?: number | null;
  warning: string | null;
  interventionId: string | null;
  /** Where the downloaded chapter of this job's id is, relative to the download folder. */
  outputPath: string | null;
  /** A completed job whose downloaded chapter no longer exists: its files were deleted or replaced. */
  outputRemoved?: boolean;
  saveAsCbz: boolean;
  splitTallImages: boolean;
  splitTargetHeightPx: number;
  revision: number;
  createdAt: number;
  updatedAt: number;
}

/**
 * One page of the download history, newest admission first, with the counts of the whole queue:
 * unfinished, completed, waiting for a person and finished (what clearing the history deletes).
 */
export interface JobHistory {
  jobs: Job[];
  page: number;
  size: number;
  total: number;
  unfinished: number;
  completed: number;
  waiting: number;
  finished: number;
}

/**
 * A downloaded chapter of a work: the chapter it holds and the listed chapter it is read for (the
 * current version of its key), and whether it holds a previous version of that chapter.
 */
export interface DownloadedChapter {
  downloadId: string;
  chapterId: string;
  chapterKey: string | null;
  listedChapterId: string;
  previousVersion: boolean;
}

/**
 * A downloaded chapter checked against every SHA-256 of its manifest: `UNREADABLE` when its files
 * are missing or no longer match the manifest's structure. Pages count from 1, in reading order.
 */
export interface ChapterVerification {
  status: 'VERIFIED' | 'MISMATCH' | 'UNREADABLE';
  pageCount: number;
  mismatchedPages: number[];
  metadataMismatch: boolean;
}

/** Global download settings applied to new admissions. */
export interface DownloadSettings {
  maxSources: number;
  maxPages: number;
  splitTargetHeightPx: number;
  saveAsCbz: boolean;
  splitTallImages: boolean;
  /** Format the saved chapter images are converted to; null keeps them as the source sent them. */
  imageFormat: ImageConversionFormat | null;
  /** Conversion quality from 1 to 100, kept even while no conversion or PNG is chosen (PNG ignores it). */
  imageQuality: number;
  /**
   * The "Converter só de" filter: only images in these formats are converted. Kept even while no
   * conversion is chosen, and empty only then.
   */
  sourceFormats: ImageSourceFormat[];
}

export const jobTerminal = (status: JobStatus) => ['COMPLETED', 'COMPLETED_WITH_WARNING', 'FAILED', 'CANCELLED'].includes(status);
