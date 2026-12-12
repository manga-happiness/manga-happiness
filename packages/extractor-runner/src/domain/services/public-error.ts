import { SourceError } from '@manga-happiness/extractor-sdk';
import type { PublicFailure } from '../models/runtime/public-failure.js';
import { RunnerError } from '../models/runtime/runner-error.js';

export function publicError(error: unknown): PublicFailure {
  if (error instanceof RunnerError) {
    return { code: error.code, message: error.message, retryable: error.status >= 500 };
  }

  if (error instanceof SourceError) {
    const status = typeof error.details.status === 'number' ? error.details.status : undefined;

    return {
      code: error.code,
      message: 'Source operation failed',
      retryable: error.code === 'HTTP_ERROR' && (status === undefined || status >= 500),
      ...(status ? { httpStatus: status } : {}),
    };
  }

  return { code: 'INTERNAL_ERROR', message: 'Runtime operation failed', retryable: false };
}
