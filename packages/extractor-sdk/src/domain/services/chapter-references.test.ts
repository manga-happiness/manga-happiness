import { describe, expect, it } from 'vitest';
import { InvalidReferenceError } from '../models/catalog/invalid-reference-error.js';
import { parseChapter, serializeChapter } from './chapter-references.js';
import type { Chapter } from '../models/catalog/chapter.js';
import type { MangasPage } from '../models/catalog/mangas-page.js';

describe('public source references', () => {
  const chapter: Chapter = {
    sourceId: 'pt.toonlivre',
    id: '9223372036854775807',
    mangaId: '9007199254740993',
    url: 'https://example.test/read/series/chapter-12-5',
    name: 'Chapter 12.5',
    number: '12.5',
    uploadedAt: '2026-11-20T12:00:00Z',
    metadata: {
      mangaId: '9007199254740993',
      chapterId: '9223372036854775807',
      access: { token: 'opaque', scopes: ['reader', null, true], revision: 2 },
    },
  };

  it('round-trips opaque chapter references and IDs beyond JavaScript precision', () => {
    const restored = parseChapter(serializeChapter(chapter));

    expect(restored).toEqual(chapter);
    expect(restored.id).toBe('9223372036854775807');
    expect(restored.metadata.mangaId).toBe('9007199254740993');
    expect(restored).not.toBe(chapter);
  });

  it('rejects numeric identities and metadata that JSON would silently corrupt', () => {
    expect(() => parseChapter({ ...chapter, id: 9007199254740992 })).toThrow(InvalidReferenceError);

    for (const metadata of [{ id: 9007199254740992 }, { token: undefined }, { id: 1n }, { date: new Date() }]) {
      expect(() => parseChapter({ ...chapter, metadata })).toThrow(InvalidReferenceError);
    }

    expect(() => parseChapter({ ...chapter, commentsUrl: 42 })).toThrow(InvalidReferenceError);
    expect(parseChapter({ ...chapter, commentsUrl: 'https://example.test/comments/12-5' }).commentsUrl).toBe(
      'https://example.test/comments/12-5',
    );

    const cyclic: Record<string, unknown> = {};

    cyclic.self = cyclic;
    expect(() => parseChapter({ ...chapter, metadata: cyclic })).toThrow(InvalidReferenceError);
  });

  it('preserves ordered manga results and pagination metadata', () => {
    const result: MangasPage = {
      page: 2,
      hasNextPage: true,
      items: ['second', 'first'].map((id) => ({
        sourceId: 'pt.test',
        id,
        title: id,
        url: `/manga/${id}`,
        metadata: {},
      })),
      metadata: { cursor: 'opaque-next', total: 49 },
    };

    expect(JSON.parse(JSON.stringify(result))).toEqual(result);
    expect(result.items.map((item) => item.id)).toEqual(['second', 'first']);
  });
});
