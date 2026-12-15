import { randomBytes } from 'node:crypto';
import { lstat, mkdir, open, readFile, rm } from 'node:fs/promises';
import { resolve } from 'node:path';
import { SourceError } from '@manga-happiness/extractor-sdk';
import type { SessionCookieInput } from '@manga-happiness/extractor-sdk';

const NAME = /^[a-f0-9]{32}$/;
const MAX_BYTES = 4 * 1024 * 1024;

/**
 * One-use cookie files shared by the runner and the solver, both under the runner's own user in
 * the runtime volume. Only their names travel through the backend, so cookie values never reach
 * the JVM. A file is read once and deleted.
 */
export class DeliveryFiles {
  private readonly directory: string;

  constructor(runtimeDirectory: string) {
    this.directory = resolve(runtimeDirectory, 'deliveries');
  }

  async write(cookies: SessionCookieInput[]): Promise<string> {
    await mkdir(this.directory, { recursive: true, mode: 0o700 });
    const name = randomBytes(16).toString('hex');
    const file = await open(resolve(this.directory, `${name}.json`), 'wx', 0o600);

    try {
      await file.writeFile(JSON.stringify(cookies));
    } finally {
      await file.close();
    }

    return name;
  }

  async take(name: string): Promise<SessionCookieInput[]> {
    if (!NAME.test(name)) {
      throw new SourceError('INVALID_RESPONSE', 'Invalid cookie delivery');
    }

    const path = resolve(this.directory, `${name}.json`);
    const info = await lstat(path).catch(() => undefined);

    if (!info?.isFile() || info.size > MAX_BYTES) {
      throw new SourceError('INVALID_RESPONSE', 'Cookie delivery is unavailable');
    }

    try {
      const value: unknown = JSON.parse(await readFile(path, 'utf8'));

      if (
        !Array.isArray(value) ||
        value.some(
          (entry) => !entry || typeof entry.url !== 'string' || typeof entry.cookie !== 'string' || Object.keys(entry).length !== 2,
        )
      ) {
        throw new SourceError('INVALID_RESPONSE', 'Invalid cookie delivery');
      }

      return value as SessionCookieInput[];
    } finally {
      await rm(path, { force: true });
    }
  }

  /** Reclaims a delivery the other process failed to claim. */
  async discard(name: string): Promise<void> {
    if (NAME.test(name)) {
      await rm(resolve(this.directory, `${name}.json`), { force: true });
    }
  }

  /** Deliveries nobody claimed belong to an ended generation. */
  async clear(): Promise<void> {
    await rm(this.directory, { recursive: true, force: true });
  }
}
