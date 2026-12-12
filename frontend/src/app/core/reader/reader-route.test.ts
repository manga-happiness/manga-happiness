import { describe, expect, it } from 'vitest';
import { readableChapterRoute, readerRoute } from './reader-route.js';

const work = { sourceId: 'toon', id: '42' };

describe('reader routes', () => {
  it('encodes every identity segment', () => {
    expect(readerRoute({ sourceId: 'pt.toon', mangaId: 'a/b', chapterId: 'c 1' })).toBe('/read/pt.toon/a%2Fb/c%201');
  });

  it('offers reading when the source is available, for every role', () => {
    expect(readableChapterRoute({ chapter: { id: 'c1' }, work, downloaded: false, online: true })).toBe('/read/toon/42/c1');
  });

  it('offers downloaded chapters of a detached work by their own identity, and nothing else', () => {
    const detached = { sourceId: 'unknown', id: 'lib-1' };

    expect(
      readableChapterRoute({
        chapter: { id: 'c1', sourceId: 'toon', mangaId: '42', downloaded: true },
        work: detached,
        downloaded: false,
        online: false,
      }),
    ).toBe('/read/toon/42/c1');
    expect(
      readableChapterRoute({ chapter: { id: 'c2', sourceId: 'toon', mangaId: '42' }, work: detached, downloaded: false, online: false }),
    ).toBeNull();
  });

  it('knows downloads from the queue for curators even without the API flag', () => {
    expect(readableChapterRoute({ chapter: { id: 'c1' }, work, downloaded: true, online: false })).toBe('/read/toon/42/c1');
  });

  it('does not read online a library chapter the source no longer lists, unless it was downloaded', () => {
    const work = { sourceId: 'toon', id: '42' };
    const gone = { id: 'c9', availableAtSource: false };

    expect(readableChapterRoute({ chapter: gone, work, downloaded: false, online: true })).toBeNull();
    expect(readableChapterRoute({ chapter: gone, work, downloaded: true, online: true })).toBe('/read/toon/42/c9');
    expect(readableChapterRoute({ chapter: { ...gone, downloaded: true }, work, downloaded: false, online: false })).toBe(
      '/read/toon/42/c9',
    );
  });
});
