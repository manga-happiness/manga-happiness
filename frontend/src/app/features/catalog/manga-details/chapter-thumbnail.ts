import type { Chapter } from '../../../core/api/catalog.models.js';

/**
 * The thumbnail a chapter row shows: its link, unless loading it already failed in this view, so a failed
 * thumbnail leaves the row without an image instead of an error frame.
 */
export function chapterThumbnail(chapter: Chapter, failed: ReadonlySet<string>): string | null {
  const link = chapter.thumbnailUrl;

  return link && !failed.has(link) ? link : null;
}
