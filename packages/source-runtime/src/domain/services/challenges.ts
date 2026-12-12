import { SourceError } from '@manga-happiness/extractor-sdk';

export function isSourceBlock(error: unknown): error is SourceError {
  return error instanceof SourceError && ['CHALLENGE', 'READER_VERIFICATION_REQUIRED'].includes(error.code);
}
