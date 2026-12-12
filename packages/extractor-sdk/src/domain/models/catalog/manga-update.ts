import type { Manga } from './manga.js';
import type { Chapter } from './chapter.js';

export interface MangaUpdate {
  manga: Manga;
  chapters?: Chapter[];
}
