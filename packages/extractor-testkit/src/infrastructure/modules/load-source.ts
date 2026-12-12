import { isAbsolute, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { parseSourceManifest, selectPackageSource, SourceError } from '@manga-happiness/extractor-sdk';
import type { Source, SourceContext, SourceFactory } from '@manga-happiness/extractor-sdk';

/**
 * Loads a source factory from a module. With `sourceId`, the module is a multi-source (version 2) package
 * entrypoint and the source is selected from its `sources` export, as the runner does.
 */
export async function loadSource(module: string, context: SourceContext, exportName = 'createSource', sourceId?: string): Promise<Source> {
  const specifier = module.startsWith('.') || isAbsolute(module) ? pathToFileURL(resolve(module)).href : module;
  const exports: Record<string, unknown> = await import(specifier);

  if (sourceId !== undefined) {
    const sources = exports.sources as Record<string, { manifest?: unknown } | undefined> | undefined;
    const entry = sources && typeof sources === 'object' && Object.hasOwn(sources, sourceId) ? sources[sourceId] : undefined;

    if (!entry) {
      throw new SourceError('INVALID_SOURCE_PACKAGE', `Module does not export a source named ${sourceId}`);
    }

    return selectPackageSource(exports, parseSourceManifest(entry.manifest)).createSource(context);
  }

  const factory = exports[exportName];

  if (typeof factory !== 'function') {
    throw new Error(`Module must export a source factory named ${exportName}`);
  }

  return (factory as SourceFactory)(context);
}
