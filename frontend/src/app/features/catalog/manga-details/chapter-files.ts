import type { Chapter, ReplacedChapter } from '../../../core/api/catalog.models.js';
import type { ChapterDownloadState } from '../data-access/chapter-downloads.js';

/** What a chapter row shows: its download state, whether the files are not of the latest version, and what to open. */
export interface ChapterRowState {
  state: ChapterDownloadState | undefined;
  previousVersion: boolean;
  /** The chapter the row reads: the latest variant once it is downloaded, else the variant shown. */
  readId: string;
}

/**
 * The state of a chapter row. A row is the variant the server shows for a chapter number; once the
 * latest variant is being downloaded or downloaded, the row follows it. Otherwise it shows its own
 * download, else the files of a version it replaced (the source changed the chapter's ID). Files of
 * a previous version, or of a variant that is not the latest, are shown as downloaded and pointed
 * out, and a curator may download the latest version from the chapter menu.
 */
export function chapterRowState(chapter: Chapter, states: ReadonlyMap<string, ChapterDownloadState>): ChapterRowState {
  const latest = chapter.latestVersionId;
  const latestState = latest && latest !== chapter.id ? states.get(latest) : undefined;

  if (latest && latestState) {
    return { state: latestState, previousVersion: false, readId: latestState.kind === 'downloaded' ? latest : chapter.id };
  }

  const own = states.get(chapter.id);
  const notLatest = !!latest && latest !== chapter.id;

  if (own) {
    return { state: own, previousVersion: own.kind === 'downloaded' && (notLatest || own.previousVersion), readId: chapter.id };
  }

  for (const old of chapter.replaced ?? []) {
    const state = states.get(old.id);

    if (state?.kind === 'downloaded') {
      return { state, previousVersion: true, readId: chapter.id };
    }
  }

  return { state: undefined, previousVersion: false, readId: chapter.id };
}

/**
 * The name of the latest version when it is another variant of the chapter number, so a row whose
 * files are of a previous version says which version is the latest; null when it is the row itself.
 */
export function latestVersionName(chapter: Chapter): string | null {
  const latest = chapter.latestVersionId;

  if (!latest || latest === chapter.id) {
    return null;
  }

  return chapter.variants?.find((variant) => variant.id === latest)?.name ?? null;
}

/** The other variants of the chapter number older than the latest one, each offered for download in the chapter menu. */
export function earlierVersions(chapter: Chapter): ReplacedChapter[] {
  return (chapter.variants ?? []).filter((variant) => variant.id !== chapter.latestVersionId);
}

/** The chapter "Baixar versão mais atual" downloads: the latest variant, else the row's own chapter. */
export function latestVersionId(chapter: Chapter): string {
  return chapter.latestVersionId ?? chapter.id;
}
