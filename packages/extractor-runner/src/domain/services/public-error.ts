import { SourceError } from '@manga-happiness/extractor-sdk';
import type { PublicFailure } from '../models/runtime/public-failure.js';
import { RunnerError } from '../models/runtime/runner-error.js';

/** A site never makes its visitors wait longer than this, whatever a source reads from it. */
const LONGEST_WAIT_MS = 24 * 60 * 60 * 1000;

const instant = (value: unknown): value is number => typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;

export function publicError(error: unknown, now: number = Date.now()): PublicFailure {
  if (error instanceof RunnerError) {
    return { code: error.code, message: error.message, retryable: error.status >= 500 };
  }

  if (error instanceof SourceError) {
    const status = typeof error.details.status === 'number' ? error.details.status : undefined;

    // The site refuses the server for now: a later attempt may pass, and the pause says when verifications return.
    if (error.code === 'SERVER_BLOCKED') {
      const pausedUntil = error.details.pausedUntil;

      return {
        code: error.code,
        message: "The site refuses the server's requests",
        retryable: true,
        ...(instant(pausedUntil) ? { pausedUntil } : {}),
      };
    }

    // Trying again before the site allows it only makes the visitor wait longer.
    if (error.code === 'SOURCE_LIMITED') {
      const pausedUntil = error.details.pausedUntil;

      return {
        code: error.code,
        message: 'The site makes its visitors wait before the next attempt',
        retryable: false,
        ...(instant(pausedUntil) ? { pausedUntil: Math.min(pausedUntil, now + LONGEST_WAIT_MS) } : {}),
      };
    }

    return {
      code: error.code,
      message: 'Source operation failed',
      retryable: error.code === 'HTTP_ERROR' && (status === undefined || status >= 500),
      ...(status ? { httpStatus: status } : {}),
    };
  }

  return { code: 'INTERNAL_ERROR', message: 'Runtime operation failed', retryable: false };
}
