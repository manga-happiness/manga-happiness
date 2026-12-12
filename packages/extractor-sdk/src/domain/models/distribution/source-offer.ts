import type { SourcePackage } from './source-package.js';
import type { SourceManifest } from '../source/source-manifest.js';

export interface SourceOffer {
  manifest: SourceManifest;
  package: SourcePackage;
}
