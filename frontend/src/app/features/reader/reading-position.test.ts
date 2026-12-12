import { describe, expect, it } from 'vitest';
import type { ReaderImage } from '../../core/api/reader.models.js';
import type { ChapterProgress } from '../../core/api/reading-progress.models.js';
import { positionOf, resumeIndex } from './reading-position.js';

const image = (index: number, sourcePage: number, part = 1): ReaderImage => ({
  index,
  sourcePage,
  part,
  width: null,
  height: null,
  contentType: null,
});
/** Downloaded with page 1 split in two parts; online has one image per page. */
const downloaded = [image(0, 0), image(1, 1, 1), image(2, 1, 2), image(3, 2)];
const online = [image(0, 0), image(1, 1), image(2, 2)];
const saved = (sourcePage: number, part: number, imageIndex: number, state: ChapterProgress['state'] = 'reading'): ChapterProgress => ({
  sourceId: 'toon',
  mangaId: '42',
  chapterId: 'c1',
  state,
  position: state === 'reading' ? { sourcePage, part, imageIndex } : null,
  revision: 1,
  updatedAt: 1,
});

describe('resume index', () => {
  it('lets an explicit image win and clamps it to the chapter', () => {
    expect(resumeIndex(downloaded, saved(2, 1, 3), 1)).toBe(1);
    expect(resumeIndex(downloaded, null, 40)).toBe(3);
  });

  it('resumes a partial chapter on the same source page and part', () => {
    expect(resumeIndex(downloaded, saved(1, 2, 2), null)).toBe(2);
  });

  it('carries the source page between downloaded and online readings', () => {
    expect(resumeIndex(online, saved(1, 2, 2), null)).toBe(1);
    expect(resumeIndex(downloaded, saved(2, 1, 2), null)).toBe(3);
  });

  it('falls back to the index and then to a valid start', () => {
    expect(resumeIndex(online, saved(9, 1, 2), null)).toBe(2);
    expect(resumeIndex(online, saved(9, 1, 7), null)).toBe(0);
    expect(resumeIndex(online, saved(0, 1, 0, 'read'), null)).toBe(0);
    expect(resumeIndex([], saved(1, 1, 1), null)).toBe(0);
  });

  it('describes the first image of a screen', () => {
    expect(positionOf(downloaded, 2)).toEqual({ sourcePage: 1, part: 2, imageIndex: 2 });
    expect(positionOf(downloaded, 9)).toBeNull();
  });
});
