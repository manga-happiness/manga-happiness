import { describe, expect, it } from 'vitest';
import { createDefaultContext, defineSource, sourceLog } from '@manga-happiness/extractor-sdk';
import { CapturingSourceLogger } from '../../index.js';

describe('capturing source logger', () => {
  it('lets a source test read a warning with its severity, message and tags', async () => {
    const log = new CapturingSourceLogger();
    const manifest = {
      manifestVersion: 1 as const,
      id: 'test.logging',
      name: 'Logging',
      language: 'en-us',
      version: '1.0.0',
      capabilities: {
        popular: false,
        latestUpdates: false,
        filters: false,
        dynamicFilters: false,
        preferences: false,
        browserVerification: false,
        imageUrlResolution: false,
      },
    };
    const source = defineSource(manifest, (context) => ({
      async getSearchManga() {
        sourceLog(context).warn('page without image', { cdn: 'b' });
        sourceLog(context).debug('detail');

        return { page: 1, hasNextPage: false, items: [] };
      },
      async getMangaUpdate(input) {
        return { manga: input.manga };
      },
      async getPageList() {
        return [];
      },
      async getImage() {
        throw new Error('unused');
      },
    }))(createDefaultContext({ log }));

    await source.getSearchManga({ page: 1, query: 'x' });
    expect(log.at('warn')).toEqual([{ level: 'warn', message: 'page without image', tags: { cdn: 'b' } }]);
    expect(log.records.map((record) => record.level)).toEqual(['warn', 'debug']);
    log.clear();
    expect(log.records).toEqual([]);
  });
});
