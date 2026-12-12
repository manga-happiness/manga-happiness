import type { Chapter } from './chapter.js';
import type { Manga } from './manga.js';

export interface LocalWork {
  key: string;
  manga: Manga;
  chapters: Chapter[];
}
