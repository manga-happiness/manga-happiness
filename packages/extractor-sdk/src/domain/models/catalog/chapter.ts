import type { SourceReference } from './source-reference.js';

export interface Chapter extends SourceReference {
  mangaId: string;
  name: string;
  /** Preserve decimal/special chapter numbering without numeric coercion. */
  number?: string;
  scanlator?: string;
  /** ISO-8601 UTC instant, when the source provides a date. */
  uploadedAt?: string;
  /**
   * Public HTTP(S) address of this chapter's discussion on the source site. Consumers drop values
   * that are not absolute HTTP(S) URLs with a host and without embedded credentials.
   */
  commentsUrl?: string;
  /**
   * Public HTTP(S) address of this chapter's thumbnail (since SDK 1.2.0). Consumers drop values that
   * are not absolute HTTP(S) URLs with a host and without embedded credentials.
   */
  thumbnailUrl?: string;
}
