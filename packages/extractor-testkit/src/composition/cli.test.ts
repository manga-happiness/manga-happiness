import { spawn } from 'node:child_process';
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import type { Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { tmpdir } from 'node:os';
import { resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import type { Chapter, Manga, Page } from '@manga-happiness/extractor-sdk';

const project = fileURLToPath(new URL('../../../../', import.meta.url));
const cli = fileURLToPath(new URL('../../dist/composition/cli.js', import.meta.url));
const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jVZkAAAAASUVORK5CYII=', 'base64');

function run(file: string, args: string[]): Promise<{ status: number | null; stdout: string; stderr: string }> {
  return new Promise((resolve, reject) => {
    const child = spawn(process.execPath, [file, ...args], {
      cwd: project,
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    let stdout = '';
    let stderr = '';

    child.stdout.on('data', (chunk) => {
      stdout += chunk;
    });
    child.stderr.on('data', (chunk) => {
      stderr += chunk;
    });
    const timer = setTimeout(() => {
      child.kill();
      reject(new Error('Standalone consumer timed out'));
    }, 10000);

    child.on('error', (error) => {
      clearTimeout(timer);
      reject(error);
    });
    child.on('close', (status) => {
      clearTimeout(timer);
      resolve({ status, stdout, stderr });
    });
  });
}

describe('standalone CLI and direct-import example', () => {
  let directory: string;
  let server: Server;
  let preferences: string;
  let base: string;
  let manga: Manga;
  let chapter: Chapter;
  let page: Page;
  let observedIdentity: { userAgent: string | undefined; cookie: string | undefined };

  beforeEach(async () => {
    directory = await mkdtemp(resolve(tmpdir(), 'manga-happiness-testkit-'));
    server = createServer((request, response) => {
      observedIdentity = {
        userAgent: request.headers['user-agent'],
        cookie: request.headers.cookie,
      };

      if (request.url === '/image') {
        response.writeHead(200, { 'content-type': 'image/png', 'content-length': png.byteLength });
        response.end(png);

        return;
      }

      const data = request.url?.startsWith('/search?')
        ? { page: 1, hasNextPage: false, items: [manga] }
        : request.url === '/manga/manga-1'
          ? manga
          : request.url === '/manga/manga-1/chapters'
            ? [chapter]
            : request.url === '/chapter/chapter-1/pages'
              ? [page]
              : undefined;

      response.writeHead(data ? 200 : 404, {
        'content-type': 'application/json',
        'set-cookie': 'runtime=latest; Path=/; HttpOnly',
      });
      response.end(JSON.stringify(data ?? { error: 'not found' }));
    });
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
    manga = {
      sourceId: 'test.controlled',
      id: 'manga-1',
      title: 'Controlled manga',
      url: `${base}/manga/manga-1`,
      metadata: {},
    };
    chapter = {
      sourceId: manga.sourceId,
      id: 'chapter-1',
      mangaId: manga.id,
      name: 'Chapter 1',
      url: `${base}/chapter/chapter-1`,
      metadata: { upstreamId: '9223372036854775807' },
    };
    page = {
      sourceId: manga.sourceId,
      id: 'page-1',
      chapterId: chapter.id,
      index: 0,
      url: `${base}/image`,
      metadata: {},
    };
    preferences = resolve(directory, 'preferences.json');
    await writeFile(preferences, JSON.stringify({ baseUrl: base }));
  });

  afterEach(async () => {
    server.closeAllConnections();
    await new Promise<void>((resolve) => server.close(() => resolve()));

    if (!directory.startsWith(`${resolve(tmpdir())}${sep}manga-happiness-testkit-`)) {
      throw new Error('Unexpected temporary path');
    }

    await rm(directory, { recursive: true });
  });

  it('executes search, update, pages and image via JSON without application processes', async () => {
    const invoke = async (method: string, input: unknown, output?: string) => {
      const path = resolve(directory, `${method}.json`);

      await writeFile(path, JSON.stringify(input));
      const result = await run(cli, [
        '--factory',
        '@manga-happiness/extractor-testkit/example',
        '--preferences',
        preferences,
        '--method',
        method,
        '--input',
        path,
        ...(output ? ['--output', output] : []),
      ]);

      expect(result.status, result.stderr).toBe(0);

      return JSON.parse(result.stdout);
    };

    expect((await invoke('getSearchManga', { page: 1, query: 'controlled' })).items).toEqual([manga]);
    const update = await invoke('getMangaUpdate', {
      manga,
      fetchDetails: true,
      fetchChapters: true,
    });

    expect(update.chapters[0]).toEqual(chapter);
    expect(await invoke('getPageList', update.chapters[0])).toEqual([page]);
    const output = resolve(directory, 'cli.png');
    const image = await invoke('getImage', page, output);

    expect(image.bytes).toBe(png.byteLength);
    expect(await readFile(output)).toEqual(png);
  }, 15000);

  it('runs the direct-import consumer and preserves an existing output', async () => {
    const output = resolve(directory, 'direct.png');
    const script = resolve(project, 'examples/direct-import.mjs');
    const args = ['@manga-happiness/extractor-testkit/example', preferences, 'controlled', output];
    const result = await run(script, args);

    expect(result.status, result.stderr).toBe(0);
    expect(JSON.parse(result.stdout).chapter.metadata.upstreamId).toBe('9223372036854775807');
    expect(await readFile(output)).toEqual(png);
    const again = await run(script, args);

    expect(again.status).toBe(1);
    expect(await readFile(output)).toEqual(png);
    await expect(readFile(`${output}.part`)).rejects.toMatchObject({ code: 'ENOENT' });
  }, 15000);

  it('applies explicit identity configuration and reports optional capability errors as JSON', async () => {
    const identity = resolve(directory, 'identity.json');
    const input = resolve(directory, 'search.json');

    await writeFile(
      identity,
      JSON.stringify({
        identity: { userAgent: 'Standalone/1', policy: 'fixed' },
        cookies: [{ url: base, cookie: 'reader=verified; Path=/' }],
      }),
    );
    await writeFile(input, JSON.stringify({ page: 1 }));
    const result = await run(cli, [
      '--factory',
      '@manga-happiness/extractor-testkit/example',
      '--preferences',
      preferences,
      '--identity',
      identity,
      '--method',
      'getSearchManga',
      '--input',
      input,
    ]);

    expect(result.status, result.stderr).toBe(0);
    expect(observedIdentity).toEqual({ userAgent: 'Standalone/1', cookie: 'reader=verified' });
    const unsupported = await run(cli, [
      '--factory',
      '@manga-happiness/extractor-testkit/example',
      '--method',
      'getPopularManga',
      '--input',
      input,
    ]);

    expect(unsupported.status).toBe(1);
    expect(JSON.parse(unsupported.stderr)).toMatchObject({ error: 'UNSUPPORTED_CAPABILITY' });
  }, 15000);

  it('loads one source from a multi-source package entrypoint by its ID', async () => {
    const manifest = (id: string) => ({
      manifestVersion: 1,
      id,
      name: 'Shared CLI fixture',
      language: id.split('.')[0],
      version: '1.0.0',
      entrypoint: 'index.mjs',
      capabilities: {
        popular: false,
        latestUpdates: false,
        filters: false,
        dynamicFilters: false,
        preferences: false,
        browserVerification: false,
        imageUrlResolution: false,
      },
    });
    const module = resolve(directory, 'shared.mjs');
    const input = resolve(directory, 'search.json');

    await writeFile(
      module,
      `const make = (manifest) => ({ manifest, createSource: () => ({ manifest, async getSearchManga() { return { page: 1, hasNextPage: false, items: [{ sourceId: manifest.id, id: '1', title: manifest.language, url: 'https://example.test/m', metadata: {} }] }; } }) });
export const sources = { 'en.cli': make(${JSON.stringify(manifest('en.cli'))}), 'pt.cli': make(${JSON.stringify(manifest('pt.cli'))}) };`,
    );
    await writeFile(input, JSON.stringify({ page: 1 }));
    const selected = await run(cli, ['--factory', module, '--source', 'pt.cli', '--method', 'getSearchManga', '--input', input]);

    expect(selected.status, selected.stderr).toBe(0);
    expect(JSON.parse(selected.stdout)).toMatchObject({ items: [{ sourceId: 'pt.cli', title: 'pt' }] });
    const missing = await run(cli, ['--factory', module, '--source', 'fr.cli', '--method', 'getSearchManga', '--input', input]);

    expect(missing.status).toBe(1);
    expect(JSON.parse(missing.stderr)).toMatchObject({ error: 'INVALID_SOURCE_PACKAGE' });
  }, 15000);

  it('executes the complete runtime direct-import example and restores newer persisted cookies', async () => {
    const config = resolve(directory, 'runtime.json');
    const settings = {
      version: 1,
      sourceId: 'test.controlled',
      sessionDirectory: './sessions',
      identity: { userAgent: 'RuntimeExample/1', policy: 'fixed' },
      initialCookies: [{ url: base, cookie: 'seed=initial; Path=/' }],
      preferences: { baseUrl: base },
      browser: { profileDirectory: './profiles', headless: false },
      flareSolverr: { endpoint: base, networkKey: 'direct', timeoutMs: 1000 },
    };

    await writeFile(config, JSON.stringify(settings));
    const output = resolve(directory, 'runtime.png');
    const direct = await run(resolve(project, 'examples/standalone-runtime.mjs'), [
      '@manga-happiness/extractor-testkit/example',
      config,
      'controlled',
      output,
    ]);

    expect(direct.status, direct.stderr).toBe(0);
    const result = JSON.parse(direct.stdout);

    expect(await readFile(output)).toEqual(png);
    expect(direct.stdout).not.toMatch(/seed=|runtime=|HttpOnly|userAgent/);
    const session = JSON.parse(await readFile(resolve(directory, 'sessions', `${result.sessionId}.json`), 'utf8'));

    expect(
      session.state.cookies.cookies.some((cookie: { key: string; value: string }) => cookie.key === 'runtime' && cookie.value === 'latest'),
    ).toBe(true);
    settings.initialCookies = [{ url: base, cookie: 'runtime=obsolete; Path=/' }];
    await writeFile(config, JSON.stringify(settings));
    const input = resolve(directory, 'runtime-search.json');

    await writeFile(input, JSON.stringify({ page: 1 }));
    const again = await run(cli, [
      '--factory',
      '@manga-happiness/extractor-testkit/example',
      '--runtime-config',
      config,
      '--method',
      'getSearchManga',
      '--input',
      input,
    ]);

    expect(again.status, again.stderr).toBe(0);
    expect(observedIdentity.userAgent).toBe('RuntimeExample/1');
    expect(observedIdentity.cookie).toContain('runtime=latest');
    expect(observedIdentity.cookie).not.toContain('obsolete');
  }, 15000);
  it('cleans the disposable smoke context when configuration fails before source network access', async () => {
    const config = resolve(directory, 'smoke-runtime.json');

    await writeFile(config, JSON.stringify({ version: 1, sourceId: 'test.mismatched', sessionDirectory: './persistent' }));
    const output = resolve(directory, 'failed-smoke');
    const result = await run(resolve(project, 'scripts/smoke-source.mjs'), [
      '--source',
      'test.controlled',
      '--module',
      resolve(project, 'packages/extractor-testkit/dist/composition/example-source.js'),
      '--runtime-config',
      config,
      '--output',
      output,
    ]);

    expect(result.status).toBe(2);
    const report = JSON.parse(await readFile(resolve(output, 'report.json'), 'utf8'));

    expect(report).toMatchObject({
      result: 'blocked',
      sessionMode: 'ephemeral',
      sessionCleanup: { completed: true, discardedState: true },
    });
    expect(report.stages[0]).toMatchObject({
      stage: 'configuration',
      errorCode: 'IDENTITY_CONFLICT',
    });
    await expect(readFile(resolve(directory, 'persistent'))).rejects.toMatchObject({
      code: 'ENOENT',
    });
  }, 15000);
});
