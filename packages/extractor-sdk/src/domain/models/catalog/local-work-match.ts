import type { Manga } from './manga.js';
import type { LocalChapterMatch } from './local-chapter-match.js';

export interface LocalWorkMatch {
  key: string;
  manga: (Pick<Manga, 'id'> & Partial<Pick<Manga, 'url' | 'title' | 'metadata'>>) | null;
  chapters: LocalChapterMatch[];
}
