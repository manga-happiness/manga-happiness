import { SourceError } from '../models/source/source-error.js';
import { assertNoChallengeHeader, isChallengeInterstitial } from './challenges.js';

export async function readSourceJson<T>(response: Response, url = response.url): Promise<T> {
  await assertNoChallengeHeader(response, url);
  const body = (await response.text()).trimStart();
  const details = { url, status: response.status };

  if (body.startsWith('<') && isChallengeInterstitial(body.slice(0, 8192))) {
    throw new SourceError('CHALLENGE', 'Cloudflare challenge HTML', { ...details, challengeSignal: 'interstitial' });
  }

  if (!response.ok) {
    throw new SourceError('HTTP_ERROR', 'Source JSON request failed', details);
  }

  if (!body || body.startsWith('<')) {
    throw new SourceError('INVALID_RESPONSE', 'Source did not return JSON', details);
  }

  try {
    return JSON.parse(body) as T;
  } catch {
    throw new SourceError('INVALID_RESPONSE', 'Source returned malformed JSON', details);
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
