import { describe, expect, it } from 'vitest';
import { chapterMatchesStatus } from './chapter-matches-status.js';

describe('chapter status matching', () => {
  it('matches reading in progress as unread and started', () => {
    expect(chapterMatchesStatus(['unread'], 'reading', false)).toBe(true);
    expect(chapterMatchesStatus(['started'], 'reading', false)).toBe(true);
    expect(chapterMatchesStatus(['completed'], 'reading', false)).toBe(false);
  });

  it('combines status options and observes progress and copy changes independently', () => {
    const selection = ['downloaded', 'started'] as const;

    expect(chapterMatchesStatus(selection, 'read', true)).toBe(true);
    expect(chapterMatchesStatus(selection, 'read', false)).toBe(false);
    expect(chapterMatchesStatus(selection, 'reading', false)).toBe(true);
    expect(chapterMatchesStatus(selection, undefined, false)).toBe(false);
    expect(chapterMatchesStatus([], undefined, false)).toBe(true);
  });
});
