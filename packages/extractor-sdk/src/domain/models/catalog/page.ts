import type { SourceReference } from './source-reference.js';

export interface Page extends SourceReference {
  chapterId: string;
  /** Zero-based source order; the output manifest determines generated part order. */
  index: number;
  imageUrl?: string;
}
