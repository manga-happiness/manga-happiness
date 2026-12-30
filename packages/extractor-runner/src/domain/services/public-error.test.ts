import { describe, expect, it } from 'vitest';
import { SourceError } from '@manga-happiness/extractor-sdk';
import { publicError } from './public-error.js';

const NOW = 1_800_000_000_000;
const HOUR = 60 * 60 * 1000;

describe('public errors', () => {
  it('says until when a site makes its visitors wait, never with the text of the site', () => {
    const limited = (pausedUntil?: unknown) =>
      publicError(new SourceError('SOURCE_LIMITED', 'PRIVATE site text', pausedUntil === undefined ? {} : { pausedUntil }), NOW);

    expect(limited(NOW + 6 * HOUR)).toEqual({
      code: 'SOURCE_LIMITED',
      message: 'The site makes its visitors wait before the next attempt',
      retryable: false,
      pausedUntil: NOW + 6 * HOUR,
    });
    expect(limited(NOW + 30 * 24 * HOUR).pausedUntil).toBe(NOW + 24 * HOUR);

    for (const invalid of [undefined, 'tomorrow', -1, 1.5, Number.NaN]) {
      expect(limited(invalid)).not.toHaveProperty('pausedUntil');
    }
  });

  it('keeps the pause of a source that blocks the server as it is', () => {
    expect(publicError(new SourceError('SERVER_BLOCKED', 'Blocked', { pausedUntil: NOW }), NOW)).toMatchObject({
      code: 'SERVER_BLOCKED',
      retryable: true,
      pausedUntil: NOW,
    });
  });
});
