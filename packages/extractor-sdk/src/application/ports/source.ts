import type { SourceManifest } from '../../domain/models/source/source-manifest.js';
import type { MangaUpdateInput } from '../../domain/models/catalog/manga-update-input.js';
import type { SearchInput } from '../../domain/models/catalog/search-input.js';
import type { OperationOptions } from '../../domain/models/source/operation-options.js';
import type { Chapter } from '../../domain/models/catalog/chapter.js';
import type { Manga } from '../../domain/models/catalog/manga.js';
import type { MangasPage } from '../../domain/models/catalog/mangas-page.js';
import type { MangaUpdate } from '../../domain/models/catalog/manga-update.js';
import type { Page } from '../../domain/models/catalog/page.js';
import type { ImageResponse } from '../../domain/models/http/image-response.js';
import type { FilterDefinition } from '../../domain/models/source/filter-definition.js';
import type { PreferenceDefinition } from '../../domain/models/source/preference-definition.js';
import type { UpstreamIdentity } from '../../domain/models/source/upstream-identity.js';

export interface Source {
  readonly manifest: SourceManifest;
  readonly upstreamIdentity?: UpstreamIdentity;
  getSearchManga(input: SearchInput, options?: OperationOptions): Promise<MangasPage>;
  getPopularManga(page: number, options?: OperationOptions): Promise<MangasPage>;
  getLatestUpdates(page: number, options?: OperationOptions): Promise<MangasPage>;
  getMangaUpdate(input: MangaUpdateInput, options?: OperationOptions): Promise<MangaUpdate>;
  getPageList(chapter: Chapter, options?: OperationOptions): Promise<Page[]>;
  getImageUrl(page: Page, options?: OperationOptions): Promise<string>;
  getImage(page: Page, options?: OperationOptions): Promise<ImageResponse>;
  getCover(manga: Manga, options?: OperationOptions): Promise<ImageResponse>;
  /**
   * The image of [chapter]'s `thumbnailUrl` (since SDK 1.2.0). The default requests it as an image
   * through the source transport; without `thumbnailUrl` it fails with `INVALID_ARGUMENT`.
   */
  getChapterThumbnail(chapter: Chapter, options?: OperationOptions): Promise<ImageResponse>;
  getFilters(options?: OperationOptions): Promise<FilterDefinition[]>;
  getPreferences(): Promise<PreferenceDefinition[]>;
}
