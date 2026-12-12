import type { Chapter } from '../../../core/api/catalog.models.js';

/** The server computes the reading order from canonical chapter numbers; the interface only follows it. */
export function chaptersInReadingOrder(chapters: readonly Chapter[]): Chapter[] {
  return chapters.toSorted((a, b) => a.readingOrder - b.readingOrder);
}
