import type { SourceManifest } from '@manga-happiness/extractor-sdk';

export interface PreparedSourcePackage {
  packageVersion: number;
  hash: string;
  directory: string;
  manifest: SourceManifest;
}
