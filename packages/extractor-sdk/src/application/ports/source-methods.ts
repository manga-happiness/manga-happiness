import type { Source } from './source.js';

export type SourceMethods = Pick<Source, 'getSearchManga' | 'getMangaUpdate' | 'getPageList' | 'getImage'> &
  Partial<Omit<Source, 'manifest' | 'getSearchManga' | 'getMangaUpdate' | 'getPageList' | 'getImage'>>;
