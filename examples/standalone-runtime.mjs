import { createStandaloneContextFromFile } from '@manga-happiness/source-runtime';
import { loadSource, writeImage } from '@manga-happiness/extractor-testkit';

const [factoryModule, configFile, query = '', output = 'runtime-image'] = process.argv.slice(2);

if (!factoryModule || !configFile) {
  throw new Error('Usage: node examples/standalone-runtime.mjs <factory-module> <runtime.json> [query] [image-output]');
}

const context = await createStandaloneContextFromFile(configFile);

try {
  const source = await loadSource(factoryModule, context);
  const search = await source.getSearchManga({ page: 1, query });

  if (!search.items[0]) {
    throw new Error('No matching manga');
  }

  const update = await source.getMangaUpdate({
    manga: search.items[0],
    fetchDetails: true,
    fetchChapters: true,
  });

  if (!update.chapters?.[0]) {
    throw new Error('No chapters');
  }

  const pages = await source.getPageList(update.chapters[0]);

  if (!pages[0]) {
    throw new Error('No pages');
  }

  const image = await writeImage(await source.getImage(pages[0]), output);

  console.log(JSON.stringify({ sessionId: context.session.id, manga: update.manga, chapter: update.chapters[0], image }, null, 2));
} finally {
  await context.close();
}
