import { SourceError } from '../models/source/source-error.js';

export async function readSourceJson<T>(response: Response, url = response.url): Promise<T> {
  const body = await response.text();

  if (!body.trim() || body.trimStart().startsWith('<')) {
    throw new SourceError(
      /cf-chl-|challenge-platform|just a moment|cloudflare/i.test(body.slice(0, 8192)) ? 'CHALLENGE' : 'INVALID_RESPONSE',
      'Source did not return JSON',
      { url, status: response.status },
    );
  }

  try {
    return JSON.parse(body) as T;
  } catch {
    throw new SourceError('INVALID_RESPONSE', 'Source returned malformed JSON', {
      url,
      status: response.status,
    });
  }
}

export function sourceIdText(value: unknown, field = 'id'): string {
  if (typeof value !== 'string' || !value) {
    throw new SourceError('INVALID_RESPONSE', `${field} must be nonempty text; numeric upstream IDs are not coerced`);
  }

  return value;
}

export function positivePage(page: number): number {
  if (!Number.isSafeInteger(page) || page < 1) {
    throw new SourceError('INVALID_ARGUMENT', 'Page must be a positive integer');
  }

  return page;
}
