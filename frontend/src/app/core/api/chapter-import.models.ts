export type ImportSessionState =
  'UPLOADING' | 'ANALYZING' | 'REVIEW' | 'QUEUED' | 'APPLYING' | 'PAUSED' | 'DONE' | 'CANCELLED' | 'DISCARDED';
export type ImportItemKind = 'ARCHIVE' | 'FOLDER';
export type ImportOutcome = 'IMPORTED' | 'SKIPPED' | 'INVALID' | 'FAILED' | 'CANCELLED';
export type SuggestionLayer = 'MANIFEST' | 'COMIC_INFO' | 'MIHON' | 'NAME';
export type ImportBlocker = 'NOTHING_MARKED' | 'PENDING_ITEMS' | 'CONFLICTS';

/** Published limits of an import session. */
export interface ImportLimits {
  maxFileBytes: number;
  maxSessionBytes: number;
  maxFiles: number;
  maxItems: number;
  expiryMillis: number;
  /** The space every pending import (drafts and the queue) shares. */
  maxPendingBytes: number;
}

/** Upload limits administrators configure on "Configurações do servidor". */
export interface ImportSettings {
  maxFileBytes: number;
  maxSessionBytes: number;
  maxFiles: number;
  /** The space every pending import (drafts and the queue) shares; never below [maxSessionBytes]. */
  maxPendingBytes: number;
}

export const GIB = 1024 * 1024 * 1024;
/** Bounds the server accepts for [ImportSettings], so the form can explain them before saving. */
export const IMPORT_SETTINGS_BOUNDS = {
  minFileBytes: 1024 * 1024,
  maxFileBytes: 1024 * GIB,
  maxSessionBytes: 16 * 1024 * GIB,
  maxFiles: 1_000_000,
};

export function validImportSettings(settings: ImportSettings): boolean {
  const bounds = IMPORT_SETTINGS_BOUNDS;

  return (
    Number.isInteger(settings.maxFiles) &&
    settings.maxFiles >= 1 &&
    settings.maxFiles <= bounds.maxFiles &&
    settings.maxFileBytes >= bounds.minFileBytes &&
    settings.maxFileBytes <= bounds.maxFileBytes &&
    settings.maxSessionBytes >= settings.maxFileBytes &&
    settings.maxSessionBytes <= bounds.maxSessionBytes &&
    settings.maxPendingBytes >= settings.maxSessionBytes &&
    settings.maxPendingBytes <= bounds.maxSessionBytes
  );
}

export interface ImportChapter {
  id: string;
  name: string;
  number: string | null;
  canonicalNumber: string | null;
  downloaded: boolean;
  /** A version a repost replaced; importing into it does not download the chapter the work lists now. */
  previousVersion: boolean;
  /** A local chapter an earlier import created; the source does not list it. */
  local: boolean;
}

/** A local chapter an item creates in its work because the source lists no chapter for it. */
export interface ImportLocalChapter {
  /** The number as it is displayed; null when the chapter has none. */
  number: string | null;
  name: string;
}

export interface ImportItem {
  id: string;
  position: number;
  /** Relative path of the archive or folder, as received. */
  path: string;
  name: string;
  kind: ImportItemKind;
  bytes: number;
  imageCount: number;
  invalidReason: string | null;
  identity: { sourceId: string; mangaId: string; chapterId: string; number: string | null } | null;
  comicSeries: string | null;
  comicNumber: string | null;
  /** The `Title` of the item's `ComicInfo.xml`, which names a local chapter of an archive. */
  comicTitle?: string | null;
  folderTitle: string | null;
  chapterName: string;
  /** Canonical number recognized with the assigned or suggested work. */
  number: string | null;
  suggestedLibraryId: string | null;
  suggestionLayer: SuggestionLayer | null;
  assignment: {
    libraryId: string;
    chapterId: string | null;
    origin: 'MANIFEST' | 'USER';
    chapterChosen: boolean;
    /** The local chapter the item creates; set instead of [chapterId]. */
    local?: ImportLocalChapter | null;
  } | null;
  chapter: ImportChapter | null;
  marked: boolean;
  conflict: boolean;
  result: { outcome: ImportOutcome; reason: string | null; jobId: string | null } | null;
  /** Other imports of the queue that also bring this item's chapter, in queue order. */
  elsewhere?: ImportElsewhere[];
}

/** Another import of the queue with the same chapter: its owner and its place, counted from 1. */
export interface ImportElsewhere {
  sessionId: string;
  ownerName: string | null;
  position: number;
}

export interface ImportSession {
  id: string;
  state: ImportSessionState;
  replaceExisting: boolean;
  uploadedFiles: number;
  uploadedBytes: number;
  createdAt: number;
  updatedAt: number;
  expiresAt: number;
  limits: ImportLimits;
  blockers: ImportBlocker[];
  items: ImportItem[];
  /** Titles of the library works the items point at or suggest, by library ID. */
  works: Record<string, string>;
  ownerName?: string | null;
  /** Whether the queue is applying it now, also while its pause or cancellation waits for the current chapter. */
  running?: boolean;
  /** Its place in the queue, counted from 1. */
  queuePlace?: number | null;
  queuedAt?: number | null;
  finishedAt?: number | null;
  /** Whether its failed chapters can be imported again from the files it kept. */
  retryable?: boolean;
}

/** An import as the queue, the history and the drafts list it. */
export interface ImportBatch {
  id: string;
  state: ImportSessionState;
  ownerName: string | null;
  /** Whether the queue is applying it now, also while its pause or cancellation waits for the current chapter. */
  running: boolean;
  /** Whether its failed chapters can be imported again from the files it kept. */
  retryable?: boolean;
  replaceExisting: boolean;
  uploadedFiles: number;
  uploadedBytes: number;
  items: number;
  /** Valid items marked to be imported. */
  marked: number;
  /** Marked items that already have a result. */
  handled: number;
  outcomes: Partial<Record<ImportOutcome, number>>;
  /** The typed reasons of each outcome with how many items gave them, such as why items failed. */
  reasons?: Partial<Record<ImportOutcome, Record<string, number>>>;
  /** Titles of the library works its marked items go into. */
  titles: string[];
  createdAt: number;
  updatedAt: number;
  queuedAt: number | null;
  finishedAt: number | null;
}

export interface ImportHistory {
  batches: ImportBatch[];
  page: number;
  size: number;
  total: number;
}

/** The caller's drafts with the bytes they take, the bytes every pending import takes and the shared limit. */
export interface ImportDrafts {
  drafts: ImportBatch[];
  draftBytes: number;
  pendingBytes: number;
  maxPendingBytes: number;
}

export type ImportQueueAction = 'pause' | 'resume' | 'cancel';

/** The page sizes of the import history; the first is the default. */
export const IMPORT_HISTORY_SIZES = [20, 50, 100] as const;

export interface ImportWork {
  libraryId: string;
  title: string;
  sourceId: string;
  /** Whether the work is NSFW; hidden among the suggestions while the review's NSFW switch is on. */
  nsfw?: boolean;
  /** Its other names, so it can be found by any of them. */
  alternativeTitles?: string[];
}

export interface ImportUpload {
  path: string;
  bytes: number;
  replaced: boolean;
}

/**
 * Error body of the import API; [limit] is the published limit an upload exceeded. A refusal by the
 * shared pending space also carries the bytes of the caller's drafts and of everything else pending.
 */
export interface ImportError {
  code: string;
  limit: number | null;
  draftBytes?: number | null;
  otherBytes?: number | null;
}

const IMAGE = /\.(?:jpe?g|png|webp|gif|avif)$/i;
const ARCHIVE = /\.(?:cbz|zip)$/i;
const METADATA = /^(?:comicinfo\.xml|manifest\.json)$/i;

/** Whether the import accepts a file at this relative path; other files of a folder are left out. */
export function importable(path: string): boolean {
  const name = path.slice(path.lastIndexOf('/') + 1);

  if (ARCHIVE.test(name)) {
    return true;
  }

  // Images and metadata belong to a folder: only archives may be chosen on their own.
  return path.includes('/') && (IMAGE.test(name) || METADATA.test(name));
}

/** Whether the server still moves the session on by itself: analyzing it, or with it waiting or applied in the queue. */
export const working = (state: ImportSessionState) => state === 'ANALYZING' || state === 'QUEUED' || state === 'APPLYING';

/** Whether the session is a draft of its owner: being uploaded, analyzed or reviewed. */
export const draft = (state: ImportSessionState) => state === 'UPLOADING' || state === 'ANALYZING' || state === 'REVIEW';

/** Whether the session is in the queue: waiting, being applied or paused. */
export const queued = (state: ImportSessionState) => state === 'QUEUED' || state === 'APPLYING' || state === 'PAUSED';

/** Whether the session is in the history: done or cancelled. */
export const finished = (state: ImportSessionState) => state === 'DONE' || state === 'CANCELLED';
