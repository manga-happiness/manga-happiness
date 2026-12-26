import { randomBytes } from 'node:crypto';
import { lstat, mkdir, open, readFile, rm } from 'node:fs/promises';
import { resolve } from 'node:path';
import { SourceError } from '@manga-happiness/extractor-sdk';
import type { SessionCookieInput } from '@manga-happiness/extractor-sdk';
import type { SolverPage } from '@manga-happiness/source-runtime';

const NAME = /^[a-f0-9]{32}$/;
const MAX_BYTES = 4 * 1024 * 1024;
/** A page has up to 8 MiB of text, which JSON may escape. */
const MAX_PAGE_BYTES = 32 * 1024 * 1024;

type PageContent = Omit<SolverPage, 'cookies'>;

/**
 * One-use files with the cookies and pages the runner and the solver exchange, both under the runner's own user in
 * the runtime volume. Only their names travel through the backend, so neither ever reaches the JVM. A file is read
 * once and deleted.
 */
export class DeliveryFiles {
  private readonly directory: string;

  constructor(runtimeDirectory: string) {
    this.directory = resolve(runtimeDirectory, 'deliveries');
  }

  write(cookies: SessionCookieInput[]): Promise<string> {
    return this.store(cookies);
  }

  writePage({ url, status, contentType, body }: PageContent): Promise<string> {
    return this.store({ url, status, contentType, body } satisfies PageContent);
  }

  async take(name: string): Promise<SessionCookieInput[]> {
    const value = await this.claim(name, MAX_BYTES);

    if (
      !Array.isArray(value) ||
      value.some((entry) => !entry || typeof entry.url !== 'string' || typeof entry.cookie !== 'string' || Object.keys(entry).length !== 2)
    ) {
      throw new SourceError('INVALID_RESPONSE', 'Invalid cookie delivery');
    }

    return value as SessionCookieInput[];
  }

  async takePage(name: string): Promise<PageContent> {
    const value = (await this.claim(name, MAX_PAGE_BYTES)) as Partial<PageContent> | null;

    if (
      typeof value?.url !== 'string' ||
      !Number.isInteger(value.status) ||
      typeof value.contentType !== 'string' ||
      typeof value.body !== 'string'
    ) {
      throw new SourceError('INVALID_RESPONSE', 'Invalid page delivery');
    }

    return value as PageContent;
  }

  private async store(value: unknown): Promise<string> {
    await mkdir(this.directory, { recursive: true, mode: 0o700 });
    const name = randomBytes(16).toString('hex');
    const file = await open(resolve(this.directory, `${name}.json`), 'wx', 0o600);

    try {
      await file.writeFile(JSON.stringify(value));
    } finally {
      await file.close();
    }

    return name;
  }

  private async claim(name: string, maximum: number): Promise<unknown> {
    if (!NAME.test(name)) {
      throw new SourceError('INVALID_RESPONSE', 'Invalid delivery');
    }

    const path = resolve(this.directory, `${name}.json`);
    const info = await lstat(path).catch(() => undefined);

    if (!info?.isFile() || info.size > maximum) {
      throw new SourceError('INVALID_RESPONSE', 'Delivery is unavailable');
    }

    try {
      return JSON.parse(await readFile(path, 'utf8'));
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
