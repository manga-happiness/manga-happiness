import type { ChapterStatus } from '../../../core/api/chapter-status.models.js';
import type { ReadingState } from '../../../core/api/reading-progress.models.js';

export function chapterMatchesStatus(selected: readonly ChapterStatus[], reading: ReadingState | undefined, downloaded: boolean): boolean {
  return (
    selected.length === 0 ||
    selected.some((status) => {
      switch (status) {
        case 'unread':
          return reading !== 'read';
        case 'downloaded':
          return downloaded;
        case 'started':
          return reading === 'reading';
        case 'completed':
          return reading === 'read';
      }
    })
  );
}
