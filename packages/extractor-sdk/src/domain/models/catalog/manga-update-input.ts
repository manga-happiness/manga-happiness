import type { Chapter } from './chapter.js';
import type { Manga } from './manga.js';

export interface MangaUpdateInput {
  manga: Manga;
  chapters?: Chapter[];
  fetchDetails: boolean;
  fetchChapters: boolean;
}
