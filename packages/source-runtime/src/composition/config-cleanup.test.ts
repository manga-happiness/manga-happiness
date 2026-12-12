import { mkdtemp, mkdir, readFile, readdir, rm, stat, writeFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import type { BrowserPage } from '@manga-happiness/extractor-sdk';
import { tmpdir } from 'node:os';
import { join, resolve, sep } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { AtomicFileSessionStore, createEphemeralStandaloneContextFromFile, SessionManager } from '../index.js';

describe('disposable smoke sessions', () => {
  let directory: string;
  let configFile: string;

  beforeEach(async () => {
    directory = await mkdtemp(join(tmpdir(), 'manga-happiness-cleanup-test-'));
    configFile = join(directory, 'runtime.json');
  });
  afterEach(async () => {
    if (!resolve(directory).startsWith(`${resolve(tmpdir())}${sep}manga-happiness-cleanup-test-`)) {
      throw new Error('Unexpected test directory');
    }

    await rm(directory, { recursive: true, force: true });
  });

  it('ignores saved sessions/profiles and removes only its owned temporary state', async () => {
    const store = new AtomicFileSessionStore(join(directory, 'persistent'));
    const session = await new SessionManager(store).open({
      sourceId: 'test.cleanup',
      accountId: 'default',
      networkKey: 'direct',
    });

    await session.mergeCookies('https://source.test/', ['reader_session=previous; Path=/; HttpOnly'], session.generation);
    const profile = join(directory, 'persistent-profile');

    await mkdir(profile);
    await writeFile(join(profile, 'user-owned-marker'), 'preserve');
    await writeFile(
      configFile,
      JSON.stringify({
        version: 1,
        sourceId: 'test.cleanup',
        sessionId: session.id,
        sessionDirectory: './persistent',
        browser: { profileDirectory: './persistent-profile' },
      }),
    );
    const disposable = await createEphemeralStandaloneContextFromFile(configFile);
    const temporary = disposable.temporaryDirectory;
    const privateRef = disposable.references!.put({ token: 'disposable-private-token' });

    expect(disposable.session.id).not.toBe(session.id);
    expect(disposable.session.cookieHeader('https://source.test/')).toBe('');
    await disposable.session.mergeCookies('https://source.test/', ['reader_session=new; Path=/; HttpOnly'], disposable.session.generation);
    expect((await stat(temporary)).isDirectory()).toBe(true);
    await disposable.close();
    await disposable.close();
    expect(disposable.references!.get(privateRef)).toBeUndefined();
    expect(disposable.session.cookieHeader('https://source.test/')).toBe('');
    await expect(stat(temporary)).rejects.toMatchObject({ code: 'ENOENT' });
    expect(await readFile(join(profile, 'user-owned-marker'), 'utf8')).toBe('preserve');
    expect((await store.read(session.id))!.state.cookies.cookies).toMatchObject([{ key: 'reader_session', value: 'previous' }]);
    await expect(disposable.http.request({ url: 'https://source.test/' })).rejects.toMatchObject({
      code: 'CANCELLED',
    });
  });

  it('starts consecutive attempts with different IDs and no cookies from the previous attempt', async () => {
    await writeFile(configFile, JSON.stringify({ version: 1, sourceId: 'test.cleanup' }));
    const first = await createEphemeralStandaloneContextFromFile(configFile);

    await first.session.mergeCookies('https://source.test/', ['interactive=pending; Path=/'], first.session.generation);
    await first.close();
    const second = await createEphemeralStandaloneContextFromFile(configFile);

    try {
      expect(second.session.id).not.toBe(first.session.id);
      expect(second.temporaryDirectory).not.toBe(first.temporaryDirectory);
      expect(second.session.cookieHeader('https://source.test/')).toBe('');
    } finally {
      await second.close();
    }

    await expect(stat(second.temporaryDirectory)).rejects.toMatchObject({ code: 'ENOENT' });
  });

  it('closes a real browser and removes its profile after an attempt', async () => {
    const server = createServer((_request, response) => {
      response.writeHead(200, {
        'content-type': 'text/html',
        'set-cookie': 'reader=pending; Path=/; HttpOnly',
      });
      response.end('<html><body><img src="/chapter.png"></body></html>');
    });

    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    const base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;

    await writeFile(
      configFile,
      JSON.stringify({
        version: 1,
        sourceId: 'test.cleanup',
        browser: {
          headless: true,
          ...(process.env.MANGA_BROWSER_EXECUTABLE ? { executablePath: process.env.MANGA_BROWSER_EXECUTABLE } : {}),
        },
      }),
    );
    const context = await createEphemeralStandaloneContextFromFile(configFile);
    let page: BrowserPage | undefined;

    try {
      const result = await context.browser!.resolve({
        operationId: 'cleanup-browser',
        origin: base,
        url: base,
        reason: 'Controlled reader',
        reference: { chapterId: 'one' },
        timeoutMs: 10000,
        async collect(browserPage, signal) {
          page = browserPage;
          await browserPage.goto(base, signal);

          return browserPage.imageUrls();
        },
        validate: (urls) => urls.length === 1,
      });

      expect(result).toEqual([`${base}/chapter.png`]);
      expect(await readdir(join(context.temporaryDirectory, 'profiles', context.session.id))).not.toHaveLength(0);
      await context.close();
      await expect(page!.goto(base)).rejects.toThrow();
      await expect(stat(context.temporaryDirectory)).rejects.toMatchObject({ code: 'ENOENT' });
      expect(context.session.cookieHeader(base)).toBe('');
    } finally {
      await context.close();
      server.closeAllConnections();
      await new Promise<void>((resolve) => server.close(() => resolve()));
    }
  }, 15000);
});
