import { resolve } from 'node:path';
import { mkdir, readFile, rename, rm, writeFile } from 'node:fs/promises';
import { randomUUID } from 'node:crypto';
import { SourceError } from '@manga-happiness/extractor-sdk';
import type { DistributionCredentialStore } from '../../application/stores/distribution-credential-store.js';
import type { DistributionHeader } from '../../domain/models/distribution/distribution-header.js';
import { validateDistributionHeaders } from '../../domain/services/distribution-headers.js';

/** Runtime-owned write-only header storage. */
export class FileDistributionCredentialStore implements DistributionCredentialStore {
  private entries = new Map<string, DistributionHeader[]>();
  private pending: Promise<void> = Promise.resolve();

  private constructor(private readonly directory: string) {}

  static async open(directory: string): Promise<FileDistributionCredentialStore> {
    const store = new FileDistributionCredentialStore(resolve(directory));

    try {
      await mkdir(store.directory, { recursive: true, mode: 0o700 });
      let document: unknown;

      try {
        const bytes = await readFile(resolve(store.directory, 'credentials.json'));

        if (bytes.length > 1024 * 1024) {
          throw new Error('Invalid storage');
        }

        document = JSON.parse(bytes.toString('utf8'));
      } catch (error) {
        if ((error as NodeJS.ErrnoException).code === 'ENOENT') {
          return store;
        }

        throw error;
      }

      if (
        !document ||
        typeof document !== 'object' ||
        !('version' in document) ||
        document.version !== 1 ||
        !('entries' in document) ||
        !Array.isArray(document.entries)
      ) {
        throw new Error('Invalid storage');
      }

      for (const entry of document.entries as unknown[]) {
        if (!Array.isArray(entry) || entry.length !== 2 || typeof entry[0] !== 'string' || store.entries.has(entry[0])) {
          throw new Error('Invalid storage');
        }

        store.entries.set(entry[0], validateDistributionHeaders(entry[1]));
      }

      return store;
    } catch {
      throw new SourceError('INVALID_RESPONSE', 'Repository credential storage is unavailable');
    }
  }

  get(indexUrl: string): DistributionHeader[] | undefined {
    return structuredClone(this.entries.get(indexUrl));
  }

  set(indexUrl: string, input: readonly DistributionHeader[] | null): Promise<void> {
    const headers = input === null ? [] : validateDistributionHeaders(input);
    const operation = this.pending.then(async () => {
      const next = new Map(this.entries);

      if (headers.length === 0) {
        next.delete(indexUrl);
      } else {
        next.set(indexUrl, headers);
      }

      await this.persist(next);
      this.entries = next;
    });

    this.pending = operation.catch(() => {});

    return operation;
  }

  private async persist(entries: Map<string, DistributionHeader[]>): Promise<void> {
    const temporary = resolve(this.directory, '.credential-' + randomUUID());

    try {
      const bytes = JSON.stringify({ version: 1, entries: [...entries] });

      if (Buffer.byteLength(bytes) > 1024 * 1024) {
        throw new Error('Storage limit');
      }

      await writeFile(temporary, bytes, { flag: 'wx', mode: 0o600, flush: true });
      await rename(temporary, resolve(this.directory, 'credentials.json'));
    } catch {
      throw new SourceError('INVALID_RESPONSE', 'Repository credential storage is unavailable');
    } finally {
      await rm(temporary, { force: true }).catch(() => {});
    }
  }
}
