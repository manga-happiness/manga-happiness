import type { JsonObject } from '@manga-happiness/extractor-sdk';

/** Structured-clone form of an error crossing a thread boundary; never a message of untyped code or an upstream body. */
export interface ThreadError {
  name: string;
  message: string;
  code?: string;
  status?: number;
  details?: JsonObject;
  capability?: string;
  /** Class name and code locations of an untyped error, for diagnostics only. */
  origin?: string;
}
