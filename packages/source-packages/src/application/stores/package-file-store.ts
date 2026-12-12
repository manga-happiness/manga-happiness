import type { SourceFactory, SourceManifest } from '@manga-happiness/extractor-sdk';
import type { PreparedSourcePackage } from '../../domain/models/package/prepared-source-package.js';

/** Package files behind an execution catalog. */
export interface PackageFileStore {
  readonly root: string;
  restore(digest: string, expected: SourceManifest, packageVersion?: number): Promise<PreparedSourcePackage>;
  import(prepared: PreparedSourcePackage, revision: string): Promise<SourceFactory>;
  discard(digest: string): Promise<void>;
}
