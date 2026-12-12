import type { SourcePackageMetadata } from './source-package-metadata.js';
import type { SourceManifest } from '../source/source-manifest.js';

export interface ReceivedSourceOffer {
  manifest: SourceManifest;
  package: SourcePackageMetadata;
}
