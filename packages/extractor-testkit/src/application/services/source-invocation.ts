import { SourceError } from '@manga-happiness/extractor-sdk';
import type { Chapter, MangaUpdateInput, Manga, OperationOptions, Page, SearchInput, Source } from '@manga-happiness/extractor-sdk';
import type { ImageOutput } from '../ports/image-output.js';

/** Calls one public source method by name; image methods hand the stream to the output. */
export async function invokeSourceMethod(
  source: Source,
  method: string,
  input: unknown,
  options: OperationOptions,
  output?: ImageOutput,
): Promise<unknown> {
  switch (method) {
    case 'getSearchManga':
      return source.getSearchManga(input as SearchInput, options);
    case 'getPopularManga':
      return source.getPopularManga((input as { page: number }).page, options);
    case 'getLatestUpdates':
      return source.getLatestUpdates((input as { page: number }).page, options);
    case 'getMangaUpdate':
      return source.getMangaUpdate(input as MangaUpdateInput, options);
    case 'getPageList':
      return source.getPageList(input as Chapter, options);
    case 'getImageUrl':
      return source.getImageUrl(input as Page, options);
    case 'getFilters':
      return source.getFilters(options);
    case 'getPreferences':
      return source.getPreferences();
    case 'getImage': {
      if (!output) {
        throw new Error('getImage requires --output <image-file>');
      }

      return output(await source.getImage(input as Page, options));
    }
    case 'getCover': {
      if (!output) {
        throw new Error('getCover requires --output <image-file>');
      }

      return output(await source.getCover(input as Manga, options));
    }
    default:
      throw new SourceError('UNSUPPORTED_CAPABILITY', `Unknown public method: ${method}`);
  }
}
