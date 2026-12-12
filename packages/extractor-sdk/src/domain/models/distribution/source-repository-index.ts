import type { SourceOffer } from './source-offer.js';

export interface SourceRepositoryIndex {
  indexVersion: number;
  name: string;
  sources: SourceOffer[];
}
