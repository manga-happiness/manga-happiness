import type { PackagedSource } from '../application/ports/packaged-source.js';
import type { SourceFactory } from '../application/ports/source-factory.js';
import type { SourceManifest } from '../domain/models/source/source-manifest.js';
import { SourceError } from '../domain/models/source/source-error.js';
import { parseSourceManifest, sameSourceManifest } from '../domain/services/source-contracts.js';

/**
 * Selects one source from the exports of a package entrypoint (`sources[id]`). The exported
 * manifest must equal the declared one, so the host never runs a source other than the one it validated.
 */
export function selectPackageSource(exports: Record<string, unknown>, manifest: SourceManifest): PackagedSource {
  const sources = exports.sources;

  if (!sources || typeof sources !== 'object' || Array.isArray(sources) || !Object.hasOwn(sources, manifest.id)) {
    throw new SourceError('INVALID_SOURCE_PACKAGE', 'Package entrypoint does not export the selected source');
  }

  const entry = (sources as Record<string, unknown>)[manifest.id];

  if (!entry || typeof entry !== 'object') {
    throw new SourceError('INVALID_SOURCE_PACKAGE', 'Package entrypoint does not export the selected source');
  }

  const { manifest: exported, createSource } = entry as { manifest?: unknown; createSource?: unknown };

  if (typeof createSource !== 'function' || !sameSourceManifest(parseSourceManifest(exported), manifest)) {
    throw new SourceError('INVALID_SOURCE_PACKAGE', 'Exported source differs from its declarative manifest');
  }

  return { manifest: parseSourceManifest(exported), createSource: createSource as SourceFactory };
}
