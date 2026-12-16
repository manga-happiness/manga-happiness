import { errorCodeMessage } from '../../../core/api/api-errors.js';

const KNOWN_REASONS = new Set([
  'INTERVENTION_REQUIRED',
  'SERVER_BLOCKED',
  'NO_CHAPTERS',
  'TIMEOUT',
  'SOURCE_UNAVAILABLE',
  'SOURCE_NOT_INSTALLED',
  'RUNTIME_UNAVAILABLE',
  'LIBRARY_NOT_FOUND',
  'LIBRARY_SOURCE_UNKNOWN',
]);

/** Translation key of the typed reason of a skipped or failed work; unknown codes read as a generic failure. */
export function checkReasonKey(code: string): string {
  if (KNOWN_REASONS.has(code)) {
    return `checks.reason.${code}`;
  }

  const message = errorCodeMessage(code);

  return message === 'errors.generic' ? 'checks.reason.OTHER' : message;
}
