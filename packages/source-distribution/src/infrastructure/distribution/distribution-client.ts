import { validateDistributionHeaders } from '../../domain/services/distribution-headers.js';
import { SourceError, parseSourceRepositoryIndex } from '@manga-happiness/extractor-sdk';
import type { SourceRepositoryIndex } from '@manga-happiness/extractor-sdk';
import { open, realpath } from 'node:fs/promises';
import { isAbsolute, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import type { DistributionHeader } from '../../domain/models/distribution/distribution-header.js';
import type { DistributionOptions } from './distribution-options.js';

/** Distribution has no access to a manga session, CookieJar or configured identity. */
export class DistributionClient {
  private readonly transport: typeof fetch;

  constructor(private readonly options: DistributionOptions = {}) {
    this.transport = options.transport ?? fetch;
  }

  /** Validate draft settings without consulting or changing saved credentials. */
  async testIndex(input: string, inputHeaders: readonly DistributionHeader[] = []): Promise<SourceRepositoryIndex> {
    const url = this.validateIndexUrl(input).href;
    const headers = validateDistributionHeaders(inputHeaders);
    const preview = new DistributionClient({
      ...this.options,
      credentialStore: {
        get: (target) => (target === url ? structuredClone(headers) : undefined),
        async set() {
          throw new SourceError('INVALID_ARGUMENT', 'Repository test credentials are read-only');
        },
      },
    });

    return preview.index(url);
  }

  credentialHeaders(indexUrl: string): DistributionHeader[] {
    return structuredClone(this.options.credentialStore?.get(this.validateIndexUrl(indexUrl).href) ?? []);
  }

  credentialStatus(indexUrl: string): boolean {
    return this.options.credentialStore?.get(this.validateIndexUrl(indexUrl).href) !== undefined;
  }

  credentialNames(indexUrl: string): string[] {
    return this.options.credentialStore?.get(this.validateIndexUrl(indexUrl).href)?.map((header) => header.name) ?? [];
  }

  async setCredential(indexUrl: string, headers: readonly DistributionHeader[] | null): Promise<void> {
    const url = this.validateIndexUrl(indexUrl);

    if (!this.options.credentialStore) {
      throw new SourceError('INVALID_RESPONSE', 'Repository credential storage is unavailable');
    }

    await this.options.credentialStore.set(url.href, headers);
  }

  private async headers(url: URL, indexUrl?: string): Promise<Record<string, string>> {
    const headers: Record<string, string> = {
      Accept: 'application/json, application/octet-stream',
      'User-Agent': 'MangaHappiness-Distribution/1',
    };
    const github = url.origin === 'https://api.github.com' ? /^\/repos\/([^/]+\/[^/]+)\/contents\//i.exec(url.pathname) : null;

    if (github) {
      headers.Accept = 'application/vnd.github.raw+json';
      headers['X-GitHub-Api-Version'] = '2022-11-28';
    }

    if (!indexUrl) {
      return headers;
    }

    const index = this.validateIndexUrl(indexUrl);
    const configured = this.options.credentialStore?.get(index.href);

    if (!configured) {
      return headers;
    }

    const apply = () => {
      const merged = new Headers(headers);

      for (const header of configured) {
        merged.set(header.name, header.value);
      }

      return Object.fromEntries(merged);
    };

    if (index.protocol === 'file:') {
      const document = await this.index(index.href);
      const repositories = new Set(
        document.sources
          .map((offer) => {
            const target = new URL(offer.package.url);

            return target.origin === 'https://api.github.com'
              ? /^\/repos\/([^/]+\/[^/]+)\/contents\//i.exec(target.pathname)?.[1]?.toLowerCase()
              : undefined;
          })
          .filter((value): value is string => value !== undefined),
      );

      if (github && repositories.size === 1 && repositories.has(github[1]!.toLowerCase())) {
        return apply();
      }

      return headers;
    }

    if (url.origin !== index.origin) {
      return headers;
    }

    const indexGitHub = index.origin === 'https://api.github.com' ? /^\/repos\/([^/]+\/[^/]+)\/contents\//i.exec(index.pathname) : null;
    const allowed = indexGitHub
      ? github?.[1]?.toLowerCase() === indexGitHub[1]!.toLowerCase()
      : url.pathname.startsWith(index.pathname.slice(0, index.pathname.lastIndexOf('/') + 1));

    return allowed ? apply() : headers;
  }

  validateIndexUrl(input: string): URL {
    let url: URL;

    try {
      url = new URL(input);
    } catch {
      throw new SourceError('INVALID_ARGUMENT', 'Invalid repository index URL');
    }

    if (url.protocol !== 'file:') {
      return this.validateUrl(input);
    }

    if (!this.options.localIndexRoot || url.host || url.search || url.hash) {
      throw new SourceError('INVALID_ARGUMENT', 'Local repository indexes require a configured root');
    }

    try {
      this.requireContained(resolve(this.options.localIndexRoot), fileURLToPath(url));
    } catch {
      throw new SourceError('INVALID_ARGUMENT', 'Local repository index is outside its configured root');
    }

    return url;
  }

  private requireContained(root: string, path: string): void {
    const child = relative(root, path);

    if (!child || child === '..' || child.startsWith('..' + sep) || isAbsolute(child)) {
      throw new SourceError('INVALID_ARGUMENT', 'Local repository index is outside its configured root');
    }
  }

  private async localIndex(url: URL, maximum: number, cancellation?: AbortSignal): Promise<Uint8Array> {
    const signal = AbortSignal.any([AbortSignal.timeout(this.options.timeoutMs ?? 30_000), ...(cancellation ? [cancellation] : [])]);

    try {
      signal.throwIfAborted();
      const root = await realpath(resolve(this.options.localIndexRoot!));
      const path = await realpath(fileURLToPath(url));

      this.requireContained(root, path);
      const file = await open(path, 'r');

      try {
        const stat = await file.stat();

        if (!stat.isFile() || stat.size > maximum) {
          throw new SourceError('INVALID_RESPONSE', 'Local repository index exceeds its file limit');
        }

        const buffer = Buffer.alloc(maximum + 1);
        let length = 0;

        while (length <= maximum) {
          signal.throwIfAborted();
          const result = await file.read(buffer, length, buffer.length - length, null);

          if (result.bytesRead === 0) {
            return buffer.subarray(0, length);
          }

          length += result.bytesRead;
        }

        throw new SourceError('INVALID_RESPONSE', 'Local repository index exceeds its size limit');
      } finally {
        await file.close();
      }
    } catch (error) {
      if (error instanceof SourceError) {
        throw error;
      }

      if (signal.aborted) {
        throw new SourceError('CANCELLED', 'Local repository index read was cancelled');
      }

      throw new SourceError('HTTP_ERROR', 'Local repository index is unavailable');
    }
  }

  validateUrl(input: string): URL {
    let url: URL;

    try {
      url = new URL(input);
    } catch {
      throw new SourceError('INVALID_ARGUMENT', 'Invalid distribution URL');
    }

    const local = this.options.allowLocalHttp && url.protocol === 'http:' && ['localhost', '127.0.0.1', '[::1]'].includes(url.hostname);

    if ((url.protocol !== 'https:' && !local) || url.username || url.password || url.hash) {
      throw new SourceError('INVALID_ARGUMENT', 'Distribution requires HTTPS without credentials or fragments');
    }

    return url;
  }

  async index(url: string, signal?: AbortSignal): Promise<SourceRepositoryIndex> {
    const target = this.validateIndexUrl(url);
    const maximum = this.options.maxIndexBytes ?? 4 * 1024 * 1024;
    const bytes =
      target.protocol === 'file:'
        ? await this.localIndex(target, maximum, signal)
        : await this.download(target.href, maximum, signal, target.href);
    let document: unknown;

    try {
      document = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes));
    } catch {
      throw new SourceError('INVALID_SOURCE_INDEX', 'Repository response is not valid JSON');
    }

    return parseSourceRepositoryIndex(document);
  }

  async package(url: string, declaredBytes: number, signal?: AbortSignal, repositoryUrl?: string): Promise<Uint8Array> {
    const maximum = this.options.maxPackageBytes ?? 32 * 1024 * 1024;

    if (!Number.isSafeInteger(declaredBytes) || declaredBytes <= 0 || declaredBytes > maximum) {
      throw new SourceError('INVALID_SOURCE_PACKAGE', 'Declared package size exceeds the distribution limit');
    }

    const bytes = await this.download(url, Math.min(declaredBytes, maximum), signal, repositoryUrl);

    if (bytes.length !== declaredBytes) {
      throw new SourceError('INVALID_SOURCE_PACKAGE', 'Downloaded package size differs from offer');
    }

    return bytes;
  }

  private async download(input: string, maximum: number, cancellation?: AbortSignal, repositoryUrl?: string): Promise<Uint8Array> {
    let url = this.validateUrl(input);
    const signal = AbortSignal.any([AbortSignal.timeout(this.options.timeoutMs ?? 30_000), ...(cancellation ? [cancellation] : [])]);

    try {
      for (let redirects = 0; ; redirects++) {
        signal.throwIfAborted();
        const response = await this.transport(url, {
          signal,
          redirect: 'manual',
          credentials: 'omit',
          headers: await this.headers(url, repositoryUrl),
        });

        if ([301, 302, 303, 307, 308].includes(response.status)) {
          await response.body?.cancel();
          const location = response.headers.get('location');

          if (!location || redirects >= (this.options.maxRedirects ?? 5)) {
            throw new SourceError('HTTP_ERROR', 'Distribution redirect limit or target is invalid');
          }

          url = this.validateUrl(new URL(location, url).href);
          continue;
        }

        if (!response.ok) {
          await response.body?.cancel();

          throw new SourceError('HTTP_ERROR', 'Distribution endpoint returned an error', {
            status: response.status,
          });
        }

        const length = response.headers.get('content-length');

        if (length && (!/^\d+$/.test(length) || Number(length) > maximum)) {
          await response.body?.cancel();

          throw new SourceError('INVALID_RESPONSE', 'Distribution response exceeds its size limit');
        }

        if (!response.body) {
          throw new SourceError('INVALID_RESPONSE', 'Distribution response has no body');
        }

        const reader = response.body.getReader();
        const chunks: Uint8Array[] = [];
        let bytes = 0;

        try {
          for (;;) {
            signal.throwIfAborted();
            const next = await reader.read();

            if (next.done) {
              break;
            }

            bytes += next.value.length;

            if (bytes > maximum) {
              throw new SourceError('INVALID_RESPONSE', 'Distribution response exceeds its size limit');
            }

            chunks.push(next.value);
          }
        } finally {
          await reader.cancel().catch(() => {});
          reader.releaseLock();
        }

        const result = new Uint8Array(bytes);
        let offset = 0;

        for (const chunk of chunks) {
          result.set(chunk, offset);
          offset += chunk.length;
        }

        return result;
      }
    } catch (error) {
      if (error instanceof SourceError) {
        throw error;
      }

      if (signal.aborted) {
        throw new SourceError('CANCELLED', 'Distribution request was cancelled or timed out');
      }

      throw new SourceError('HTTP_ERROR', 'Distribution endpoint is unavailable');
    }
  }
}
