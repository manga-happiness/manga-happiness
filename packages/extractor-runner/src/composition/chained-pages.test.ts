import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { ChainedChapter } from '../../test/chained-chapter.js';
import { fixtureRunner, manifest } from '../../test/stdio-fixtures.js';

let site: ChainedChapter;

beforeEach(async () => {
  site = await new ChainedChapter(13).start();
});
afterEach(async () => {
  await site.close();
});

/** The pages of the chapter, and a function that gets the images of some of them, four at a time as a download does. */
async function chapter(wait: 'interactive' | 'background') {
  const { runner, load, operation } = await fixtureRunner(site, {}, site.module());
  let attempt = 0;

  await load();
  const submit = (operationId: string, method: 'getPageList' | 'getImage', input: object) =>
    runner.submit({ t: 'submit', operationId, sourceId: manifest.id, sourceRevision: 'rev-1', method, input, wait });
  const settled = async (id: string) => {
    await expect
      .poll(() => operation(id)?.operation.state, { timeout: 10000, interval: 10 })
      .toMatch(/^(SUCCEEDED|STREAMED|FAILED|STREAM_FAILED)$/);

    return operation(id)!.operation;
  };

  await submit('pages', 'getPageList', {
    chapter: { sourceId: manifest.id, id: 'c', mangaId: 'm', name: '1', url: `${site.base}/chapter`, metadata: {} },
  });
  const pages = (await settled('pages')).result as { index: number }[];
  const images = async (wanted: { index: number }[]) => {
    const states: string[] = [];
    const queue = [...wanted];

    await Promise.all(
      Array.from({ length: 4 }, async () => {
        for (let page = queue.shift(); page; page = queue.shift()) {
          const id = `image-${page.index}-${attempt++}`;

          await submit(id, 'getImage', { page });
          const { state, error } = await settled(id);

          states[page.index] = error?.code ?? state;
        }
      }),
    );

    return states;
  };

  return { runner, pages, images };
}

describe('a chapter whose pages come from one another', () => {
  it.each(['background', 'interactive'] as const)(
    'is opened once for all its images (%s)',
    async (wait) => {
      const { runner, pages, images } = await chapter(wait);

      try {
        await expect(images(pages)).resolves.toEqual(pages.map(() => 'STREAMED'));
        expect(site.opened).toBe(1);
        expect(site.used).toEqual(pages.map(({ index }) => index + 1));
        // Only the source takes turns: the images themselves still come together.
        expect(site.mostSending).toBeGreaterThan(1);
      } finally {
        await runner.close();
      }
    },
    30000,
  );

  it('goes on from the last address after an image fails', async () => {
    const { runner, pages, images } = await chapter('background');

    try {
      site.failing.add(1).add(5);
      const states = await images(pages);

      expect(states.filter((state) => state !== 'STREAMED')).toEqual(['HTTP_ERROR', 'HTTP_ERROR']);
      await expect(images([pages[0]!, pages[4]!])).resolves.toEqual(expect.arrayContaining(['STREAMED']));
      expect(site.opened).toBe(1);
      expect(site.used).toEqual(pages.map(({ index }) => index + 1));
    } finally {
      await runner.close();
    }
  }, 30000);
});
