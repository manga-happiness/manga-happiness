import { randomUUID } from 'node:crypto';
import { mkdir, open, readFile, rename, rm } from 'node:fs/promises';
import { resolve } from 'node:path';
import { parseSourceManifest, SourceError } from '@manga-happiness/extractor-sdk';
import type { SourceFactory } from '@manga-happiness/extractor-sdk';
import type { LocalSourcePackageStore } from './local-source-package-store.js';
import type { InstalledSource, PackageExecutionCatalog, PreparedSourcePackage, RemovedSource } from '@manga-happiness/source-packages';

/** Runtime-owned effective pointers. Business intent and admission remain in Kotlin. */
export class InstalledSourceCatalog implements PackageExecutionCatalog {
  private entries = new Map<string, InstalledSource>();
  private removals = new Map<string, RemovedSource>();
  private factories = new Map<string, Promise<SourceFactory>>();
  private serialization: Promise<unknown> = Promise.resolve();
  private initialized = false;

  constructor(readonly packages: LocalSourcePackageStore) {}

  async initialize(): Promise<void> {
    if (this.initialized) {
      return;
    }

    let document: unknown;

    try {
      document = JSON.parse(await readFile(resolve(this.packages.root, 'active.json'), 'utf8'));
    } catch (error) {
      if ((error as NodeJS.ErrnoException).code !== 'ENOENT') {
        throw error;
      }

      document = [];
    }

    if (document && typeof document === 'object' && !Array.isArray(document) && 'formatVersion' in document) {
      const stored = document as {
        formatVersion: number;
        installations: unknown;
        removals: RemovedSource[];
      };

      if (stored.formatVersion !== 1 || !Array.isArray(stored.removals)) {
        throw new SourceError('INVALID_SOURCE_PACKAGE', 'Unsupported installation pointer format');
      }

      for (const removal of stored.removals) {
        if (
          !removal ||
          !/^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$/.test(removal.sourceId) ||
          !/^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$/.test(removal.revision) ||
          !/^[a-f0-9]{64}$/.test(removal.hash)
        ) {
          throw new SourceError('INVALID_SOURCE_PACKAGE', 'Invalid source removal pointer');
        }

        this.removals.set(removal.sourceId, removal);
      }

      document = stored.installations;
    }

    if (!Array.isArray(document)) {
      throw new SourceError('INVALID_SOURCE_PACKAGE', 'Invalid installation pointers');
    }

    for (const input of document as InstalledSource[]) {
      if (
        !input ||
        typeof input.manifest?.id !== 'string' ||
        typeof input.revision !== 'string' ||
        !/^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$/.test(input.revision) ||
        !/^[a-f0-9]{64}$/.test(input.hash) ||
        this.entries.has(input.manifest.id)
      ) {
        throw new SourceError('INVALID_SOURCE_PACKAGE', 'Invalid installation pointer');
      }

      let entry: InstalledSource = {
        packageVersion: input.packageVersion ?? 1,
        manifest: input.manifest,
        hash: input.hash,
        revision: input.revision,
        status: 'READY',
        ...(input.activationOperationId ? { activationOperationId: input.activationOperationId } : {}),
      };

      try {
        entry.manifest = parseSourceManifest(input.manifest);
        await this.packages.restore(input.hash, entry.manifest, entry.packageVersion);
      } catch (error) {
        entry = {
          ...entry,
          status: 'INCOMPATIBLE',
          errorCode: error instanceof SourceError ? error.code : 'INVALID_SOURCE_PACKAGE',
        };
      }

      this.entries.set(entry.manifest.id, entry);
    }

    this.initialized = true;
  }

  list(): InstalledSource[] {
    return structuredClone([...this.entries.values()]);
  }

  get(sourceId: string): InstalledSource | undefined {
    const entry = this.entries.get(sourceId);

    return entry ? structuredClone(entry) : undefined;
  }

  removed(sourceId: string): RemovedSource | undefined {
    const removal = this.removals.get(sourceId);

    return removal ? structuredClone(removal) : undefined;
  }

  async factory(sourceId: string, expectedRevision?: string): Promise<SourceFactory> {
    const entry = this.entries.get(sourceId);

    if (!entry) {
      throw new SourceError('INVALID_ARGUMENT', 'Source is not installed');
    }

    if (expectedRevision !== undefined && expectedRevision !== entry.revision) {
      throw new SourceError('STALE_SESSION', 'Installed source revision changed');
    }

    if (entry.status !== 'READY') {
      throw new SourceError('INCOMPATIBLE_SOURCE_CONTRACT', 'Installed source cannot be executed');
    }

    const key = sourceId + ':' + entry.revision;
    let factory = this.factories.get(key);

    if (!factory) {
      factory = this.packages
        .restore(entry.hash, entry.manifest, entry.packageVersion)
        .then((prepared) => this.packages.import(prepared, entry.revision));
      this.factories.set(key, factory);
      void factory.catch(() => {
        if (this.factories.get(key) === factory) {
          this.factories.delete(key);
        }
      });
    }

    return factory;
  }

  activate(
    prepared: PreparedSourcePackage,
    revision: string,
    expectedRevision: string | null,
    operationId?: string,
  ): Promise<InstalledSource> {
    return this.exclusive(async () => {
      if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$/.test(revision) || revision === expectedRevision) {
        throw new SourceError('INVALID_ARGUMENT', 'A new safe installation revision is required');
      }

      const current = this.entries.get(prepared.manifest.id);

      if ((current?.revision ?? null) !== expectedRevision) {
        throw new SourceError('STALE_SESSION', 'Installation compare-and-set failed');
      }

      const manifest = parseSourceManifest(prepared.manifest);

      await this.packages.restore(prepared.hash, manifest, prepared.packageVersion);
      // Import and validate exports while the prior pointer remains authoritative.
      await this.packages.import(prepared, revision);
      const entry: InstalledSource = {
        packageVersion: prepared.packageVersion,
        manifest,
        hash: prepared.hash,
        revision,
        status: 'READY',
        ...(operationId ? { activationOperationId: operationId } : {}),
      };
      const next = new Map(this.entries).set(manifest.id, entry);
      const removals = new Map(this.removals);

      removals.delete(manifest.id);
      await this.persist(next, removals);
      this.entries = next;
      this.removals = removals;

      return structuredClone(entry);
    });
  }

  remove(sourceId: string, expectedRevision: string, operationId?: string): Promise<void> {
    return this.exclusive(async () => {
      const entry = this.entries.get(sourceId);

      if (!entry || entry.revision !== expectedRevision) {
        throw new SourceError('STALE_SESSION', 'Installation compare-and-set failed');
      }

      const next = new Map(this.entries);

      next.delete(sourceId);
      const removals = new Map(this.removals).set(sourceId, {
        sourceId,
        revision: expectedRevision,
        hash: entry.hash,
        ...(operationId ? { operationId } : {}),
      });

      await this.persist(next, removals);
      this.entries = next;
      this.removals = removals;
      this.factories.delete(sourceId + ':' + expectedRevision);
    });
  }

  private exclusive<T>(operation: () => Promise<T>): Promise<T> {
    const result = this.serialization.then(operation);

    this.serialization = result.catch(() => {});

    return result;
  }

  private async persist(entries: Map<string, InstalledSource>, removals: Map<string, RemovedSource>): Promise<void> {
    await mkdir(this.packages.root, { recursive: true });
    const temporary = resolve(this.packages.root, '.active-' + randomUUID());
    const file = await open(temporary, 'wx');

    try {
      await file.writeFile(
        JSON.stringify({
          formatVersion: 1,
          installations: [...entries.values()],
          removals: [...removals.values()],
        }) + '\n',
      );
      await file.sync();
    } finally {
      await file.close();
    }

    try {
      await rename(temporary, resolve(this.packages.root, 'active.json'));
    } finally {
      await rm(temporary, { force: true });
    }
  }
}
