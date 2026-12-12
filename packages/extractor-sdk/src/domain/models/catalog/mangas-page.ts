import type { Manga } from './manga.js';
import type { JsonObject } from '../json/json-object.js';

export interface MangasPage {
  items: Manga[];
  /** One-based public page number. */
  page: number;
  hasNextPage: boolean;
  metadata?: JsonObject;
}
