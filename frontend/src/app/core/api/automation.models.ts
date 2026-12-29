import type { CategoryRule } from './categories.models.js';

/** The default cron of the automatic updates: every 12 hours. */
export const DEFAULT_CHECK_CRON = '0 */12 * * *';

/** `PENDING` works were planned and not checked yet, or never checked when their run was interrupted. */
export type CheckOutcome = 'PENDING' | 'CHECKED' | 'SKIPPED' | 'FAILED';

/** One work of a chapter check report; the links and cover exist while the work is still in the library. */
export interface CheckItem {
  libraryId: string;
  title: string;
  sourceId: string;
  outcome: CheckOutcome;
  /** Public code of a skip or failure. */
  reason: string | null;
  discovered: number;
  at: number;
  inLibrary: boolean;
  coverUrl: string | null;
  /** Public address of the work at its source. */
  url: string | null;
  /** Source segment of the work's page. */
  librarySourceId: string | null;
  /** The status of an HTTP failure, when the source reported one. */
  httpStatus: number | null;
}

export interface CheckItemsPage {
  items: CheckItem[];
  next: string | null;
}

export interface CheckCounts {
  total: number;
  checked: number;
  withNews: number;
  failed: number;
  skipped: number;
  pending: number;
}

export interface CheckRun {
  id: string;
  origin: 'MANUAL' | 'SCHEDULED';
  libraryId: string | null;
  state: 'RUNNING' | 'COMPLETED' | 'INTERRUPTED';
  startedAt: number;
  finishedAt: number | null;
  counts: CheckCounts;
  /** `RETRY` runs check only works listed in "Erros na atualização da biblioteca". */
  scope: 'LIBRARY' | 'WORK' | 'RETRY';
}

/** The automatic updates of the server library and which works they skip. */
export interface AutomaticCheckSettings {
  enabled: boolean;
  cron: string;
  skipUnread: boolean;
  skipNotStarted: boolean;
  skipCompleted: boolean;
  skipCancelled: boolean;
  skipHiatus: boolean;
}

export interface ChapterChecks extends AutomaticCheckSettings {
  /** The next times automatic runs start, a pending one first; empty while the updates are off. */
  nextFires: number[];
  rule: CategoryRule;
  running: CheckRun | null;
  latest: CheckRun | null;
}

/** The schedules an administrator can choose for the repository index refresh, in hours; null turns it off. */
export const REFRESH_INTERVALS = [6, 12, 24, 48, 72, 168] as const;

/** One refresh of every repository index; `finishedAt` is null while it runs. */
export interface RepositoryRefreshRun {
  origin: 'MANUAL' | 'SCHEDULED';
  startedAt: number;
  finishedAt: number | null;
  refreshed: number;
  /** Indexes that could not be read; their last valid catalog stays. */
  failed: number;
  /** Offers newer than the installed version after the run. */
  updatesAvailable: number;
  /** Source updates a scheduled run started by itself. */
  updatesStarted: number;
}

export interface RepositoryRefreshSettings {
  intervalHours: number | null;
  /** Whether each scheduled refresh also updates the installed sources. */
  updateSources: boolean;
}

export interface RepositoryRefreshes extends RepositoryRefreshSettings {
  nextScheduledAt: number | null;
  /** Sources whose automatic update waits for their downloads to end. */
  updatesWaiting: boolean;
  running: RepositoryRefreshRun | null;
  latest: RepositoryRefreshRun | null;
}

/** Automatic downloads of discovered chapters and the categories they apply to. */
export interface AutomaticDownloads {
  downloadNew: boolean;
  skipDuplicates: boolean;
  rule: CategoryRule;
}

export const READAHEAD_COUNTS = [0, 1, 2, 5, 10] as const;

export interface ReadaheadOptions {
  count: (typeof READAHEAD_COUNTS)[number];
  includeOnline: boolean;
  skipRead: boolean;
}

export interface Readahead extends ReadaheadOptions {
  rule: CategoryRule;
}

export type RemovalMode = 'DISABLED' | 'USERS';

/** Positions of the removal after reading: 0 is the last chapter read, 4 the fifth before it. */
export const REMOVAL_OFFSETS = [0, 1, 2, 3, 4] as const;

export interface RemovalUser {
  id: string;
  username: string;
  disabled: boolean;
}

/** Automatic removal of downloaded files. */
export interface AutomaticRemoval {
  afterMarkedRead: boolean;
  afterReading: RemovalMode;
  offset: number;
  users: string[];
  trackerMayRemove: boolean;
  removeUnavailable: boolean;
  /** `USER_LIST_EMPTY` when the application turned the rule off. */
  disabledReason: string | null;
  rule: CategoryRule;
  candidates: RemovalUser[];
}

export type CheckMode = 'AUTO' | 'FIXED' | 'DISABLED';

/** The automatic update of one library work. */
export interface WorkSchedule {
  mode: CheckMode;
  fixedDays: number | null;
  intervalDays: number | null;
  /** The calendar day (`YYYY-MM-DD`) its next chapter is expected; null while its checks are off. */
  predictedDate: string | null;
}

/** The rule after reading needs at least one user while it is on. */
export function removalValid(value: AutomaticRemoval): boolean {
  return value.afterReading === 'DISABLED' || value.users.length > 0;
}

/** The image formats a conversion can write. */
export const IMAGE_CONVERSION_FORMATS = ['JPEG', 'WEBP', 'PNG'] as const;

export type ImageConversionFormat = (typeof IMAGE_CONVERSION_FORMATS)[number];

/**
 * The formats of the "Converter só de" filter, in the order the interface lists them: only images
 * whose real format is chosen are converted. The server answers them in its own canonical order.
 */
export const IMAGE_SOURCE_FORMATS = ['JPEG', 'PNG', 'GIF', 'WEBP', 'AVIF'] as const;

export type ImageSourceFormat = (typeof IMAGE_SOURCE_FORMATS)[number];

/** Only JPEG and WebP take a quality; PNG is lossless and has none. */
export function qualityApplies(format: ImageConversionFormat | null | undefined): format is 'JPEG' | 'WEBP' {
  return format === 'JPEG' || format === 'WEBP';
}

/** The chosen formats of the filter in the order the interface lists them, without repeats or unknown values. */
export function sourceFormatsInOrder(formats: Iterable<string> | null | undefined): ImageSourceFormat[] {
  const chosen = new Set<string>(formats ?? []);

  return IMAGE_SOURCE_FORMATS.filter((format) => chosen.has(format));
}

/** The quality range of a conversion and its default. */
export const IMAGE_CONVERSION_QUALITY = { min: 1, max: 100, default: 100 } as const;

/** Whether [value] is a whole quality from 1 to 100. */
export function imageQualityValid(value: number | null | undefined): value is number {
  return (
    typeof value === 'number' && Number.isInteger(value) && value >= IMAGE_CONVERSION_QUALITY.min && value <= IMAGE_CONVERSION_QUALITY.max
  );
}

/** The largest width or height WebP can hold; larger images are saved as JPEG instead. */
export const WEBP_MAX_DIMENSION = 16383;

/** The containers a downloaded chapter can be converted to: a CBZ file or a folder of images. */
export const CONTAINER_TARGETS = ['CBZ', 'FOLDER'] as const;

export type ContainerTarget = (typeof CONTAINER_TARGETS)[number];

/** The chapter maintenances; only one of any kind runs at a time. */
export type MaintenanceKind = 'IMAGE_FORMAT' | 'CONTAINER';

export type MaintenanceRunState = 'RUNNING' | 'CANCELLING' | 'CANCELLED' | 'COMPLETED' | 'FAILED';

/**
 * One maintenance run over the downloaded chapters; the counts add up to `total`. `format` and
 * `sourceFormats` are set only for `IMAGE_FORMAT` (`sourceFormats` null in runs started before
 * the filter, meaning every format), `quality` only for its JPEG and WebP runs and `target` only
 * for `CONTAINER`.
 */
export interface MaintenanceRun {
  id: string;
  kind: MaintenanceKind;
  format: ImageConversionFormat | null;
  quality: number | null;
  sourceFormats: ImageSourceFormat[] | null;
  target: ContainerTarget | null;
  /** Server categories of the scope; empty means every downloaded chapter. */
  categoryIds: string[];
  state: MaintenanceRunState;
  total: number;
  converted: number;
  /** Chapters already in the target format or container, left as they were. */
  already: number;
  failed: number;
  remaining: number;
  revision: number;
  startedAt: number;
  finishedAt: number | null;
  /** The administrator who started it, when known. */
  requestedBy: string | null;
  /** The chapter being processed now, or null between chapters and after the run. */
  current: MaintenanceChapter | null;
}

/**
 * The chapter a run is processing, kept only in server memory: its files handled so far out of
 * the chapter's files. The titles are editorial text from the source, when known.
 */
export interface MaintenanceChapter {
  downloadId: string;
  workTitle: string | null;
  chapterTitle: string | null;
  filesDone: number;
  filesTotal: number;
}

/** The active or last run of each maintenance, or null before the first one of that kind. */
export interface ChapterMaintenanceOverview {
  imageFormat: MaintenanceRun | null;
  container: MaintenanceRun | null;
}

/** Starts an image format conversion: PNG sends no quality, JPEG and WebP one from 1 to 100. */
export interface ImageFormatRequest {
  format: ImageConversionFormat;
  quality: number | null;
  categoryIds: string[];
  /** The "Converter só de" filter; at least one format. */
  sourceFormats: ImageSourceFormat[];
}

export interface ContainerConversionRequest {
  target: ContainerTarget;
  categoryIds: string[];
}

/** A run still holding the single maintenance slot. */
export function maintenanceActive(run: MaintenanceRun | null | undefined): boolean {
  return run?.state === 'RUNNING' || run?.state === 'CANCELLING';
}
