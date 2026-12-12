import type { SourceFactory } from '@manga-happiness/extractor-sdk';
import type { PackageFileStore } from '../stores/package-file-store.js';
import type { InstalledSource } from '../../domain/models/package/installed-source.js';
import type { PreparedSourcePackage } from '../../domain/models/package/prepared-source-package.js';
import type { RemovedSource } from '../../domain/models/package/removed-source.js';

/** Effective installations that the journal reconciles; implemented by the runner and standalone tools. */
export interface PackageExecutionCatalog {
  readonly packages: PackageFileStore;
  initialize(): Promise<void>;
  list(): InstalledSource[];
  get(sourceId: string): InstalledSource | undefined;
  removed(sourceId: string): RemovedSource | undefined;
  factory(sourceId: string, expectedRevision?: string): Promise<SourceFactory>;
  activate(
    prepared: PreparedSourcePackage,
    revision: string,
    expectedRevision: string | null,
    operationId?: string,
  ): Promise<InstalledSource>;
  remove(sourceId: string, expectedRevision: string, operationId?: string): Promise<void>;
}
