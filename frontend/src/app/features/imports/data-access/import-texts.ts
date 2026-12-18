import type { ImportOutcome, SuggestionLayer } from '../../../core/api/chapter-import.models.js';

/** Typed reasons the server gives for an invalid, skipped or failed item, each with its translation. */
const REASONS = new Set([
  'NO_IMAGES',
  'INVALID_IMAGE_BYTES',
  'INVALID_IMAGE_DIMENSIONS',
  'IMAGE_TOO_LARGE',
  'ITEM_UNREADABLE',
  'ARCHIVE_UNREADABLE',
  'ARCHIVE_UNSAFE_ENTRY',
  'ARCHIVE_TOO_MANY_ENTRIES',
  'ARCHIVE_TOO_LARGE',
  'ARCHIVE_COMPRESSION_RATIO',
  'ARCHIVE_ENTRY_SIZE',
  'SYMLINK_STORAGE_PATH',
  'ALREADY_DOWNLOADED',
  'NOT_SELECTED',
  'REPLACED',
  'PENDING',
  'OUTPUT_FAILED',
  'RECORD_FAILED',
  'IMPORT_FAILED',
  'IMPORT_WORK_NOT_IN_LIBRARY',
  'IMPORT_CHAPTER_NOT_IN_LIST',
  'CANCELLED',
]);

/** Translation key of an item reason; an unknown code is shown with a generic text, never as is. */
export function reasonKey(code: string | null | undefined): string {
  return code && REASONS.has(code) ? `imports.reason.${code}` : 'imports.reason.UNKNOWN';
}

export const outcomeKey = (outcome: ImportOutcome) => `imports.outcome.${outcome}`;

/** Translation key of the state of an import, as the lists and the import screen show it. */
export const stateKey = (state: string, running = false) =>
  running && (state === 'PAUSED' || state === 'CANCELLED') ? `imports.state.${state}_RUNNING` : `imports.state.${state}`;

export const layerKey = (layer: SuggestionLayer) => `imports.layer.${layer}`;
