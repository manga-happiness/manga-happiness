import type { OperationOptions } from '../domain/models/source/operation-options.js';
import type { Source } from '../application/ports/source.js';
import type { SourceFactory } from '../application/ports/source-factory.js';
import type { SourceMethods } from '../application/ports/source-methods.js';
import type { SourceContext } from '../application/ports/source-context.js';
import type { BrowserCapability } from '../application/ports/browser-capability.js';
import type { SourceManifest } from '../domain/models/source/source-manifest.js';
import { createDefaultContext } from './context.js';
import { SourceError } from '../domain/models/source/source-error.js';
import { UnsupportedCapabilityError } from '../domain/models/source/unsupported-capability-error.js';
import { readImageResponse } from '../application/services/images.js';

/** The context a source sees: automatic browser tasks only when its manifest declares `browserAutomation`. */
function withDeclaredBrowser(manifest: SourceManifest, context: SourceContext): SourceContext {
  const browser = context.browser;

  if (!browser?.run || manifest.capabilities.browserAutomation) {
    return context;
  }

  const verification: BrowserCapability = {
    resolve: (request) => browser.resolve(request),
    ...(browser.getResult ? { getResult: (operationId, reference) => browser.getResult!(operationId, reference) } : {}),
  };

  return { ...context, browser: verification };
}

export function defineSource(manifest: SourceManifest, create: (context: SourceContext) => SourceMethods): SourceFactory {
  return (context = createDefaultContext()): Source => {
    if (context.sourceId && context.sourceId !== manifest.id) {
      throw new SourceError('IDENTITY_CONFLICT', 'Source factory does not match this session context');
    }

    const methods = create(withDeclaredBrowser(manifest, context));
    const identity = methods.upstreamIdentity;

    if (manifest.capabilities.upstreamIdentity && (typeof identity?.toLocal !== 'function' || typeof identity.toUpstream !== 'function')) {
      throw new SourceError('INVALID_SOURCE_MANIFEST', 'The upstreamIdentity capability requires both conversion methods');
    }

    const execute = async <T>(operation: (options: OperationOptions) => Promise<T>, options: OperationOptions = {}): Promise<T> => {
      try {
        return await operation(options);
      } catch (error) {
        if (error instanceof SourceError && error.code === 'CHALLENGE' && context.recovery) {
          return context.recovery.recover(error, (signal) => operation({ ...options, signal }), options);
        }

        throw error;
      }
    };
    const unsupported = (name: string) => async () => {
      throw new UnsupportedCapabilityError(name);
    };

    return {
      manifest: structuredClone(manifest),
      ...(manifest.capabilities.upstreamIdentity && identity
        ? {
            upstreamIdentity: {
              toLocal: (input, options) => execute((opts) => identity.toLocal(input, opts), options),
              toUpstream: (input, options) => execute((opts) => identity.toUpstream(input, opts), options),
            },
          }
        : {}),
      getSearchManga: (input, options) => execute((opts) => methods.getSearchManga(input, opts), options),
      getMangaUpdate: (input, options) => execute((opts) => methods.getMangaUpdate(input, opts), options),
      getPageList: (input, options) => execute((opts) => methods.getPageList(input, opts), options),
      getImage: (input, options) => execute((opts) => methods.getImage(input, opts), options),
      getCover: async (manga, opts = {}) => {
        if (manga.sourceId !== manifest.id) {
          throw new SourceError('INVALID_ARGUMENT', 'Cover belongs to another source');
        }

        if (methods.getCover) {
          return methods.getCover(manga, opts);
        }

        if (!manga.coverUrl) {
          throw new SourceError('COVER_NOT_FOUND', 'Manga has no cover');
        }

        const url = new URL(manga.coverUrl);

        if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password) {
          throw new SourceError('INVALID_ARGUMENT', 'Cover URL is invalid');
        }

        // As the work's page shows its cover.
        const response = await context.http.request({
          url: url.href,
          headers: { Referer: manga.url },
          destination: 'image',
          initiator: manga.url,
          ...(opts.signal ? { signal: opts.signal } : {}),
        });

        return readImageResponse(response, url.href);
      },
      getChapterThumbnail: async (chapter, opts = {}) => {
        if (chapter.sourceId !== manifest.id) {
          throw new SourceError('INVALID_ARGUMENT', 'Chapter belongs to another source');
        }

        if (methods.getChapterThumbnail) {
          return methods.getChapterThumbnail(chapter, opts);
        }

        if (!chapter.thumbnailUrl) {
          throw new SourceError('INVALID_ARGUMENT', 'Chapter has no thumbnail');
        }

        const url = URL.parse(chapter.thumbnailUrl);

        if (!url || !['http:', 'https:'].includes(url.protocol) || url.username || url.password) {
          throw new SourceError('INVALID_ARGUMENT', 'Chapter thumbnail URL is invalid');
        }

        // As the chapter's page shows its thumbnail, like the default cover.
        const response = await context.http.request({
          url: url.href,
          headers: { Referer: chapter.url },
          destination: 'image',
          initiator: chapter.url,
          ...(opts.signal ? { signal: opts.signal } : {}),
        });

        return readImageResponse(response, url.href);
      },
      getPopularManga:
        manifest.capabilities.popular && methods.getPopularManga
          ? (page, options) => execute((opts) => methods.getPopularManga!(page, opts), options)
          : unsupported('popular'),
      getLatestUpdates:
        manifest.capabilities.latestUpdates && methods.getLatestUpdates
          ? (page, options) => execute((opts) => methods.getLatestUpdates!(page, opts), options)
          : unsupported('latestUpdates'),
      getImageUrl:
        manifest.capabilities.imageUrlResolution && methods.getImageUrl
          ? (page, options) => execute((opts) => methods.getImageUrl!(page, opts), options)
          : unsupported('imageUrlResolution'),
      getFilters:
        manifest.capabilities.filters && methods.getFilters
          ? (options) => execute((opts) => methods.getFilters!(opts), options)
          : unsupported('filters'),
      getPreferences:
        manifest.capabilities.preferences && methods.getPreferences
          ? () => execute(() => methods.getPreferences!())
          : unsupported('preferences'),
    };
  };
}
