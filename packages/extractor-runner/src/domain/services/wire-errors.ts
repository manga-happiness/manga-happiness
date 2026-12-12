import { SourceError, UnsupportedCapabilityError } from '@manga-happiness/extractor-sdk';
import type { JsonObject, SourceErrorCode } from '@manga-happiness/extractor-sdk';
import { RunnerError } from '../models/runtime/runner-error.js';
import type { ThreadError } from '../models/runtime/thread-error.js';

/** Keeps the typed fields the runner understands and drops everything else. */
export function toThreadError(error: unknown): ThreadError {
  if (error instanceof UnsupportedCapabilityError) {
    const capability = error.details.capability;

    return {
      name: 'UnsupportedCapabilityError',
      message: 'Unsupported capability',
      ...(typeof capability === 'string' ? { capability } : {}),
    };
  }

  if (error instanceof SourceError) {
    return { name: 'SourceError', message: 'Source operation failed', code: error.code, details: safeDetails(error.details) };
  }

  if (error instanceof RunnerError) {
    return { name: 'RunnerError', message: error.message, code: error.code, status: error.status };
  }

  if (error instanceof Error && error.name === 'AbortError') {
    return { name: 'AbortError', message: 'Operation aborted' };
  }

  return { name: 'Error', message: 'Source code failed', origin: errorOrigin(error) };
}

/** Rebuilds the typed error on the receiving thread. */
export function fromThreadError(error: ThreadError): Error {
  switch (error.name) {
    case 'UnsupportedCapabilityError':
      return new UnsupportedCapabilityError(error.capability ?? 'unknown');
    case 'SourceError':
      return new SourceError((error.code ?? 'INTERNAL') as SourceErrorCode, error.message, error.details ?? {});
    case 'RunnerError':
      return new RunnerError(error.code ?? 'INTERNAL_ERROR', error.status ?? 500, error.message);
    case 'AbortError':
      return new DOMException(error.message, 'AbortError');
    default:
      return Object.assign(new Error(error.message), error.origin ? { origin: error.origin } : {});
  }
}

/**
 * Class name and the first code locations of an error, without its message: messages of untyped
 * errors may carry values (URLs, tokens), while locations only name code.
 */
export function errorOrigin(error: unknown): string {
  const carried = (error as { origin?: unknown } | null)?.origin;

  if (typeof carried === 'string') {
    return carried;
  }

  const name = error instanceof Error ? error.name : typeof error;
  const frames = (error instanceof Error ? (error.stack ?? '') : '')
    .split('\n')
    .filter((line) => /^\s+at /.test(line))
    .slice(0, 4)
    .map((line) => line.trim().replace(/\?[^\s):]*/g, ''));

  return [name, ...frames].join(' | ').slice(0, 1000);
}

/** Only scalar details cross threads; they are diagnostics, never bodies or headers. */
function safeDetails(details: Record<string, unknown> | undefined): JsonObject {
  const safe: JsonObject = {};

  for (const [key, value] of Object.entries(details ?? {})) {
    if (typeof value === 'number' || typeof value === 'boolean' || (typeof value === 'string' && value.length <= 2048)) {
      safe[key] = value;
    }
  }

  return safe;
}
