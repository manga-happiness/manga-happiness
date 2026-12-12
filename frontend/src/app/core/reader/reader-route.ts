import type { ChapterIdentity } from '../api/reader.models.js';

/** Reader route of a chapter identity, optionally at a 1-based image; each segment is encoded independently. */
export function readerRoute(identity: ChapterIdentity): string {
  return `/read/${encodeURIComponent(identity.sourceId)}/${encodeURIComponent(identity.mangaId)}/${encodeURIComponent(identity.chapterId)}`;
}

/** What decides whether a listed chapter can be opened in the reader. */
export interface ChapterReadability {
  /** The chapter's own identity, when the API gives it (also for detached works). */
  chapter: {
    id: string;
    sourceId?: string | undefined;
    mangaId?: string | undefined;
    downloaded?: boolean | undefined;
    /** False when the library's source no longer lists the chapter, so it cannot be read online. */
    availableAtSource?: boolean | undefined;
  };
  /** The work's identity, used when the chapter has none of its own. */
  work: { sourceId: string; id: string };
  /** A completed download with files is known from the download queue (curators). */
  downloaded: boolean;
  /** The work's installed source can read online right now. */
  online: boolean;
}

/**
 * Reader route of a chapter every role can read: downloaded with its files (also in a detached
 * work), or listed by the source while it is installed and available. Null when it cannot be read.
 */
export function readableChapterRoute(value: ChapterReadability): string | null {
  const online = value.online && value.chapter.availableAtSource !== false;

  if (!value.chapter.downloaded && !value.downloaded && !online) {
    return null;
  }

  return readerRoute({
    sourceId: value.chapter.sourceId ?? value.work.sourceId,
    mangaId: value.chapter.mangaId ?? value.work.id,
    chapterId: value.chapter.id,
  });
}
