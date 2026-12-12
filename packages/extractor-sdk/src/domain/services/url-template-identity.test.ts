import { describe, expect, it } from 'vitest';
import type { LocalWork } from '../models/catalog/local-work.js';
import { urlTemplateIdentity } from './url-template-identity.js';

const reference = { sourceId: 'test.identity', url: 'https://example.test/test', metadata: {} };
const local: LocalWork = {
  key: 'opaque',
  manga: { ...reference, id: '9223372036854775807', title: 'Example' },
  chapters: [{ ...reference, id: '12.5', mangaId: '9223372036854775807', name: 'Chapter 12.5' }],
};

describe('upstream URL templates', () => {
  it('round trips textual work and chapter IDs without changing either URL', async () => {
    const identity = urlTemplateIdentity({ manga: '/br/manga/{mangaId}', chapter: '/br/manga/{mangaId}/{chapterId}.html' });
    const url = '/br/manga/9223372036854775807';
    const chapterUrl = `${url}/12.5.html`;

    expect(await identity.toUpstream({ works: [local] })).toEqual({
      works: [{ key: 'opaque', url, chapters: [{ id: '12.5', url: chapterUrl }] }],
    });
    expect(await identity.toLocal({ works: [{ key: 'opaque', url, chapters: [{ url: chapterUrl }] }] })).toEqual({
      works: [{ key: 'opaque', manga: { id: local.manga.id }, chapters: [{ url: chapterUrl, chapter: { id: '12.5' } }] }],
    });
  });

  it('rejects out-of-template URLs and chapter URLs for a different work', async () => {
    const identity = urlTemplateIdentity({ manga: '/m/{mangaId}', chapter: '/c/{mangaId}/{chapterId}' });
    const chapters = ['/c/right/4?query=1', '/c/wrong/4', '/c/right/4\n'].map((url) => ({ url, number: '4' }));

    expect(
      await identity.toLocal({
        works: [
          { key: '1', url: '/m/right', chapters },
          { key: '2', url: '/m/two/extra', chapters: [] },
        ],
      }),
    ).toEqual({
      works: [
        { key: '1', manga: { id: 'right' }, chapters: chapters.map(({ url }) => ({ url, unmatched: true })) },
        { key: '2', manga: null, chapters: [] },
      ],
    });

    const invalidChapter = { ...local.chapters[0]!, id: '4/5' };

    expect((await identity.toUpstream({ works: [{ ...local, chapters: [invalidChapter] }] })).works[0]?.chapters).toEqual([
      { id: '4/5', url: null },
    ]);
  });

  it('uses a supplied number when the source has no chapter template', async () => {
    const identity = urlTemplateIdentity({ manga: '/m/{mangaId}' });

    expect(
      await identity.toLocal({
        works: [{ key: '1', url: '/m/right', chapters: [{ url: '/unknown', number: '12.5' }, { url: '/other' }] }],
      }),
    ).toEqual({
      works: [
        {
          key: '1',
          manga: { id: 'right' },
          chapters: [
            { url: '/unknown', number: '12.5' },
            { url: '/other', unmatched: true },
          ],
        },
      ],
    });
    expect((await identity.toUpstream({ works: [local] })).works[0]?.chapters).toEqual([{ id: '12.5', url: null }]);
  });

  describe('accepted upstream source IDs', () => {
    const identity = urlTemplateIdentity({
      manga: '/series/{mangaId}',
      chapter: '/series/{mangaId}/{chapterId}',
      accepted: { '3930085636692943299': { manga: '/manga/{mangaId}/', chapter: '/manga/{mangaId}/cap-{chapterId}/' } },
    });

    it('converts works of an accepted ID with its own templates', async () => {
      expect(
        await identity.toLocal({
          upstreamSourceId: '3930085636692943299',
          works: [
            { key: '1', url: '/manga/kagurabachi/', chapters: [{ url: '/manga/kagurabachi/cap-12/' }] },
            { key: '2', url: '/series/kagurabachi', chapters: [] },
          ],
        }),
      ).toEqual({
        works: [
          { key: '1', manga: { id: 'kagurabachi' }, chapters: [{ url: '/manga/kagurabachi/cap-12/', chapter: { id: '12' } }] },
          { key: '2', manga: null, chapters: [] },
        ],
      });
    });

    it('uses the primary templates for the primary ID, an ID without templates and an omitted ID', async () => {
      const works = [{ key: '1', url: '/series/kagurabachi', chapters: [{ url: '/series/kagurabachi/12' }] }];
      const expected = {
        works: [{ key: '1', manga: { id: 'kagurabachi' }, chapters: [{ url: '/series/kagurabachi/12', chapter: { id: '12' } }] }],
      };

      expect(await identity.toLocal({ works })).toEqual(expected);
      expect(await identity.toLocal({ works, upstreamSourceId: '3636158728504296715' })).toEqual(expected);
    });

    it('always renders exports with the primary templates', async () => {
      const work: LocalWork = {
        key: 'opaque',
        manga: { ...reference, id: 'kagurabachi', title: 'Kagurabachi' },
        chapters: [{ ...reference, id: '12', mangaId: 'kagurabachi', name: 'Chapter 12' }],
      };

      expect(await identity.toUpstream({ works: [work] })).toEqual({
        works: [{ key: 'opaque', url: '/series/kagurabachi', chapters: [{ id: '12', url: '/series/kagurabachi/12' }] }],
      });
    });

    it.each([
      ['an invalid accepted template', { '3930085636692943299': { manga: '/manga/' } }],
      ['an invalid accepted chapter template', { '3930085636692943299': { manga: '/manga/{mangaId}', chapter: '/c/{mangaId}' } }],
      ['a key that is not an upstream source ID', { 'manga-online': { manga: '/manga/{mangaId}' } }],
    ])('rejects %s at creation', (_, accepted) => {
      expect(() => urlTemplateIdentity({ manga: '/series/{mangaId}', accepted })).toThrowError(
        expect.objectContaining({ code: 'INVALID_ARGUMENT' }),
      );
    });
  });
});
