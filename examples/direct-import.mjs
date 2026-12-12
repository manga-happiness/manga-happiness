import { readFile } from 'node:fs/promises';
import { createDefaultContext } from '@manga-happiness/extractor-sdk';
import { loadSource, writeImage } from '@manga-happiness/extractor-testkit';

const [module, preferencesFile, query = '', output = 'example-image'] = process.argv.slice(2);

if (!module || !preferencesFile) {
  throw new Error('Usage: node examples/direct-import.mjs <factory-module> <preferences.json> [query] [image-output]');
}

const preferences = JSON.parse(await readFile(preferencesFile, 'utf8'));
const source = await loadSource(module, createDefaultContext({ preferences }));
const search = await source.getSearchManga({ page: 1, query });

if (!search.items.length) {
  throw new Error('Source returned no matching manga');
}

const update = await source.getMangaUpdate({
  manga: search.items[0],
  fetchDetails: true,
  fetchChapters: true,
});

if (!update.chapters?.length) {
  throw new Error('Source returned no chapters');
}

const pages = await source.getPageList(update.chapters[0]);

if (!pages.length) {
  throw new Error('Source returned no pages');
}

const saved = await writeImage(await source.getImage(pages[0]), output);

console.log(JSON.stringify({ manga: update.manga, chapter: update.chapters[0], pages, image: saved }, null, 2));
