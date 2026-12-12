import type { SourceFactory } from './source-factory.js';
import type { SourceManifest } from '../../domain/models/source/source-manifest.js';

/** One source exported by a package entrypoint under `sources[id]`. */
export interface PackagedSource {
  manifest: SourceManifest;
  createSource: SourceFactory;
}
