import type { SourceReference } from './source-reference.js';

export interface Manga extends SourceReference {
  title: string;
  alternateTitles?: string[];
  coverUrl?: string;
  description?: string;
  authors?: string[];
  artists?: string[];
  genres?: string[];
  status?: 'ongoing' | 'completed' | 'hiatus' | 'cancelled' | 'unknown';
}
