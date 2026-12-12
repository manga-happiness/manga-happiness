import type { SourceManifest } from '@manga-happiness/extractor-sdk';

export interface InstalledSource {
  packageVersion: number;
  manifest: SourceManifest;
  hash: string;
  revision: string;
  status: 'READY' | 'INCOMPATIBLE';
  errorCode?: string;
  activationOperationId?: string;
}
