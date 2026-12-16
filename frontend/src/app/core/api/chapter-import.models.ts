export type ImportSessionState = 'UPLOADING' | 'ANALYZING' | 'REVIEW' | 'APPLYING' | 'DONE' | 'DISCARDED';
export type ImportItemKind = 'ARCHIVE' | 'FOLDER';
export type ImportOutcome = 'IMPORTED' | 'SKIPPED' | 'INVALID' | 'FAILED';
export type SuggestionLayer = 'MANIFEST' | 'COMIC_INFO' | 'MIHON' | 'NAME';
export type ImportBlocker = 'NOTHING_MARKED' | 'PENDING_ITEMS' | 'CONFLICTS';

/** Published limits of an import session. */
export interface ImportLimits {
  maxFileBytes: number;
  maxSessionBytes: number;
  maxFiles: number;
  maxItems: number;
  expiryMillis: number;
}

/** Upload limits administrators configure on "Configurações do servidor". */
export interface ImportSettings {
  maxFileBytes: number;
  maxSessionBytes: number;
  maxFiles: number;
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
    settings.maxSessionBytes <= bounds.maxSessionBytes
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
}

export interface ImportWork {
  libraryId: string;
  title: string;
  sourceId: string;
  /** Whether the work is NSFW; hidden among the suggestions while the review's NSFW switch is on. */
  nsfw?: boolean;
}

export interface ImportUpload {
  path: string;
  bytes: number;
  replaced: boolean;
}

/** Error body of the import API; [limit] is the published limit an upload exceeded. */
export interface ImportError {
  code: string;
  limit: number | null;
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

/** Whether the session is still in one of the steps the server runs in the background. */
export const working = (state: ImportSessionState) => state === 'ANALYZING' || state === 'APPLYING';
