import type { PackageCommand } from '../../domain/models/package/package-command.js';
import type { InstalledSource } from '../../domain/models/package/installed-source.js';
import type { PreparedSourcePackage } from '../../domain/models/package/prepared-source-package.js';
import type { PackageExecutionCatalog } from '../repositories/package-execution-catalog.js';

export interface PackageLifecycleHost {
  prepareArtifact?(command: Extract<PackageCommand, { artifactId: string }>, signal?: AbortSignal): Promise<PreparedSourcePackage>;
  readonly catalog: PackageExecutionCatalog;
  activate(
    prepared: PreparedSourcePackage,
    revision: string,
    expectedRevision: string | null,
    signal?: AbortSignal,
    operationId?: string,
  ): Promise<InstalledSource>;
  remove(sourceId: string, expectedRevision: string, signal?: AbortSignal, operationId?: string): Promise<void>;
  cleanupRemoved?(sourceId: string, revision: string): Promise<void>;
}
