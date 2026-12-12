import type { Chapter } from './chapter.js';

export type LocalChapterMatch =
  { url: string; chapter: Pick<Chapter, 'id'> } | { url: string; number: string } | { url: string; unmatched: true };
