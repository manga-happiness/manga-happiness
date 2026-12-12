import type { JsonValue } from '@manga-happiness/runtime-protocol';
import type { ExecutionImage } from './execution-image.js';
import type { ReferenceChanges } from './reference-changes.js';

/** Result of a worker call: JSON or an image, plus the references it changed. */
export interface ExecutionResult {
  value?: JsonValue;
  image?: ExecutionImage;
  references: ReferenceChanges;
}
