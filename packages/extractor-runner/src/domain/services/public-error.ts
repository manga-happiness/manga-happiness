import { SourceError } from '@manga-happiness/extractor-sdk';
import type { PublicFailure } from '../models/runtime/public-failure.js';
import { RunnerError } from '../models/runtime/runner-error.js';

export function publicError(error: unknown): PublicFailure {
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
        ...(typeof pausedUntil === 'number' && Number.isSafeInteger(pausedUntil) && pausedUntil >= 0 ? { pausedUntil } : {}),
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
