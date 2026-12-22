import { describe, expect, it } from 'vitest';
import { isPublicChapterUrl, withPublicChapterUrls } from './chapter-urls.js';

const chapter = (extra: Record<string, unknown> = {}) => ({
  sourceId: 'mangaplus',
  id: '5011',
  url: 'https://mangaplus.shueisha.co.jp/viewer/5011',
  metadata: {},
  mangaId: '100',
  name: 'Chapter 1',
  ...extra,
});

describe('chapter URLs at the runner boundary', () => {
  it('accepts absolute HTTP(S) URLs with a host', () => {
    expect(isPublicChapterUrl('https://mangaplus.shueisha.co.jp/comments/5011')).toBe(true);
    expect(isPublicChapterUrl('http://example.test/c?id=1#top')).toBe(true);
  });

  it.each([
    ['relative', '/comments/5011'],
    ['protocol relative', '//example.test/comments'],
    ['malformed', 'https://'],
    ['credentials', 'https://user:secret@example.test/comments'],
    ['username only', 'https://user@example.test/comments'],
    ['other scheme', 'javascript:alert(1)'],
    ['ftp', 'ftp://example.test/comments'],
    ['upper-case scheme', 'HTTPS://example.test/comments'],
    ['whitespace', 'https://example.test/a b'],
    ['line break', 'https://example.test/a\nb'],
    ['too long', 'https://example.test/' + 'a'.repeat(8192)],
    ['not text', 42],
  ])('rejects %s addresses', (_name, value) => {
    expect(isPublicChapterUrl(value)).toBe(false);
  });

  it('keeps valid links, leaves absent ones absent and drops only invalid fields', () => {
    const valid = chapter({ commentsUrl: 'https://mangaplus.shueisha.co.jp/comments/5011' });
    const absent = chapter({ id: '5012' });
    const invalid = chapter({ id: '5013', commentsUrl: 'https://user:pw@example.test/c', number: '3' });
    const manga = { sourceId: 'mangaplus', id: '100', url: 'https://x.test', metadata: {}, title: 'T' };

    expect(withPublicChapterUrls({ manga, chapters: [valid, absent, invalid] }, true)).toEqual({
      manga,
      chapters: [valid, absent, chapter({ id: '5013', number: '3' })],
    });
  });

  it('keeps a public thumbnail only at a level that carries it', () => {
    const thumbnailUrl = 'https://mangaplus.shueisha.co.jp/thumbnails/5011.jpg';
    const manga = { sourceId: 'mangaplus', id: '100', url: 'https://x.test', metadata: {}, title: 'T' };
    const result = { manga, chapters: [chapter({ thumbnailUrl }), chapter({ id: '5012', thumbnailUrl: '/relative.jpg' })] };

    expect(withPublicChapterUrls(result, true)).toEqual({ manga, chapters: [chapter({ thumbnailUrl }), chapter({ id: '5012' })] });
    expect(withPublicChapterUrls(result, false)).toEqual({ manga, chapters: [chapter(), chapter({ id: '5012' })] });
  });

  it('leaves results without chapters untouched', () => {
    const result = { manga: { id: '1' } };

    expect(withPublicChapterUrls(result, true)).toBe(result);
    expect(withPublicChapterUrls(null, true)).toBeNull();
  });
});
