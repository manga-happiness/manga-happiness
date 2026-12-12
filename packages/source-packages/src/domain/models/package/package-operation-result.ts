import type { SourceManifest } from '@manga-happiness/extractor-sdk';
import type { InstalledSource } from './installed-source.js';

export interface PackageOperationResult {
  packageVersion?: number;
  hash?: string;
  manifest?: SourceManifest;
  installation?: InstalledSource;
}
