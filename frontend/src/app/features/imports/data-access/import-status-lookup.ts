import type { ImportItem } from '../../../core/api/chapter-import.models.js';

export function importStatusLookup(item: ImportItem) {
  const assignment = item.assignment;

  if (assignment?.chapterId) return { libraryId: assignment.libraryId, chapterId: assignment.chapterId };

  return assignment ? null : item.identity;
}
