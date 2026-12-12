export const CHAPTER_STATUSES = ['unread', 'downloaded', 'started', 'completed'] as const;

export type ChapterStatus = (typeof CHAPTER_STATUSES)[number];

export type StatusLookup = ({ libraryId: string; sourceId?: string; mangaId?: string } | { sourceId: string; mangaId: string }) & {
  chapterId?: string;
};

export function sourceStatusLookup(sourceId: string | null, mangaId: string | null, chapterId?: string | null): StatusLookup | null {
  return sourceId && mangaId ? { sourceId, mangaId, ...(chapterId ? { chapterId } : {}) } : null;
}
