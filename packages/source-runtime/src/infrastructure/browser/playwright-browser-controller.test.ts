import { spawn } from 'node:child_process';
import type { ChildProcess } from 'node:child_process';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import type { Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { tmpdir } from 'node:os';
import { join, resolve, sep } from 'node:path';
import { chromium } from 'playwright';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { assertPrivateCdpEndpoint, PlaywrightBrowserController, SessionManager, InMemorySessionStore } from '../../index.js';

describe('controlled Chromium browser', () => {
  const executablePath = process.env.MANGA_BROWSER_EXECUTABLE;
  let server: Server;
  let base: string;
  let controller: PlaywrightBrowserController;
  let userAgent: string | undefined;
  let observedCookie: string | undefined;
  let acceptLanguage: string | undefined;
  let hangStarted: () => void;

  beforeEach(async () => {
    controller = new PlaywrightBrowserController({
      headless: Boolean(process.env.CI) || process.platform !== 'win32',
      ...(executablePath ? { executablePath } : {}),
    });
    hangStarted = () => {};
    server = createServer((request, response) => {
      userAgent = request.headers['user-agent'];
      observedCookie = request.headers.cookie;

      if (request.url === '/') acceptLanguage = request.headers['accept-language'];

      if (request.url === '/hang') {
        hangStarted();

        return;
      }

      if (request.url === '/interstitial') {
        response.writeHead(403, { 'content-type': 'text/html' });
        response.end('<html><head><script>window._cf_chl_opt = {};</script></head><body>Checking your browser</body></html>');

        return;
      }

      if (request.url === '/turnstile') {
        response.writeHead(403, { 'content-type': 'text/html' });
        response.end(
          '<html><title>Just a moment...</title><body><div id="cf-chl-widget" class="cf-turnstile" data-sitekey="key"></div></body></html>',
        );

        return;
      }

      response.writeHead(200, {
        'content-type': 'text/html',
        'set-cookie': 'browser_token=HttpOnly-value; Path=/; HttpOnly',
      });
      response.end('<html><body><img src="/image.png"><p>Controlled intervention</p></body></html>');
    });
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  });

  afterEach(async () => {
    await controller.close();
    server.closeAllConnections();
    await new Promise<void>((resolve) => server.close(() => resolve()));
  });

  it('tells a page with a challenge from the site itself', async () => {
    const session = await new SessionManager(new InMemorySessionStore()).open(
      { sourceId: 'test.challenge-page', accountId: 'default', networkKey: 'direct' },
      { identity: { userAgent: 'ControlledBrowser/1', policy: 'fixed' } },
    );
    const browser = await controller.open(session);

    try {
      await browser.page.goto(`${base}/site`);
      expect(await browser.showsChallenge()).toBe(false);
      await browser.page.goto(`${base}/interstitial`);
      expect(await browser.showsChallenge()).toBe(true);
      await browser.page.goto(`${base}/turnstile`);
      expect(await browser.showsChallenge()).toBe(false);
    } finally {
      await browser.close();
    }
  }, 20000);

  it('asks sites for the language of the source, in verifications and automatic tasks', async () => {
    const session = await new SessionManager(new InMemorySessionStore()).open(
      { sourceId: 'test.language', accountId: 'default', networkKey: 'direct' },
      { identity: { userAgent: 'ControlledBrowser/1', policy: 'fixed' } },
    );

    for (const open of ['open', 'openAutomatic'] as const) {
      const browser = await controller[open](session, undefined, { language: 'pt-BR' });

      try {
        await browser.page.goto(base);
        expect(acceptLanguage).toBe('pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7');
        expect(await browser.page.evaluate!('() => navigator.languages.join()')).toBe('pt-BR,pt,en-US,en');
      } finally {
        await browser.close();
      }
    }
  }, 20000);

  it('opens a dedicated profile with matching identity, reads HttpOnly cookies and observes resources', async () => {
    const session = await new SessionManager(new InMemorySessionStore()).open(
      { sourceId: 'test.browser', accountId: 'default', networkKey: 'direct' },
      { identity: { userAgent: 'ControlledBrowser/1', policy: 'fixed' } },
    );

    await session.mergeCookies(base, ['seed=from-runtime; Path=/; HttpOnly'], session.generation);
    const browser = await controller.open(session);
    const resources: string[] = [];

    browser.page.observeResources((resource) => {
      resources.push(resource.url);

      return resource.resourceType === 'image';
    });
    await browser.page.goto(base);
    expect(userAgent).toBe('ControlledBrowser/1');
    expect(observedCookie).toContain('seed=from-runtime');
    expect(
      (await browser.cookies()).some(
        (cookie) => cookie.cookie.includes('browser_token=HttpOnly-value') && cookie.cookie.includes('HttpOnly'),
      ),
    ).toBe(true);
    await browser.syncCookies();
    expect(session.cookieHeader(base)).toContain('browser_token=HttpOnly-value');
    expect(await browser.page.imageUrls()).toEqual([`${base}/image.png`]);
    expect(resources).toContain(`${base}/image.png`);
    expect(await controller.open(session)).toBe(browser);
    await controller.invalidate(session.id);
    expect(browser.closed).toBe(true);
  }, 20000);

  it('cancels navigation and closes its context', async () => {
    const session = await new SessionManager(new InMemorySessionStore()).open({
      sourceId: 'test.cancel',
      accountId: 'default',
      networkKey: 'direct',
    });
    const browser = await controller.open(session);
    const cancel = new AbortController();
    const started = new Promise<void>((resolve) => {
      hangStarted = resolve;
    });
    const navigation = browser.page.goto(`${base}/hang`, cancel.signal);
    const rejection = expect(navigation).rejects.toMatchObject({ name: 'AbortError' });

    await started;
    cancel.abort();
    await rejection;
    await controller.invalidate(session.id);
    expect(browser.closed).toBe(true);
  }, 20000);

  it('rejects public CDP endpoints before connecting', async () => {
    await expect(assertPrivateCdpEndpoint('http://203.0.113.1:9222')).rejects.toMatchObject({
      code: 'IDENTITY_CONFLICT',
    });
    await expect(assertPrivateCdpEndpoint('file:///browser')).rejects.toMatchObject({
      code: 'IDENTITY_CONFLICT',
    });
  });

  it('connects to a provisioned private CDP browser using an isolated source context', async () => {
    const profile = await mkdtemp(join(tmpdir(), 'manga-happiness-cdp-'));

    if (!resolve(profile).startsWith(`${resolve(tmpdir())}${sep}manga-happiness-cdp-`)) {
      throw new Error('Unexpected temporary CDP profile');
    }

    let processHandle: ChildProcess | undefined;

    try {
      processHandle = spawn(
        executablePath ?? chromium.executablePath(),
        // Playwright adds --no-sandbox to the browsers it launches; this one is spawned directly, and
        // Ubuntu 23.10+ blocks the unprivileged user namespaces the Chromium sandbox needs.
        ['--headless=new', '--no-sandbox', '--remote-debugging-port=0', `--user-data-dir=${profile}`, 'about:blank'],
        { stdio: 'ignore', windowsHide: true },
      );
      let port: string | undefined;
      const deadline = Date.now() + 10000;

      while (!port && Date.now() < deadline) {
        try {
          port = (await readFile(join(profile, 'DevToolsActivePort'), 'utf8')).split('\n')[0];
        } catch {
          await new Promise((resolve) => setTimeout(resolve, 20));
        }
      }

      expect(port).toBeTruthy();
      await controller.close();
      controller = new PlaywrightBrowserController({
        cdpEndpoint: `http://127.0.0.1:${port}`,
        headless: true,
      });
      const session = await new SessionManager(new InMemorySessionStore()).open(
        { sourceId: 'test.cdp', accountId: 'default', networkKey: 'direct' },
        { identity: { userAgent: 'PrivateCDP/1', policy: 'fixed' } },
      );
      const browser = await controller.open(session);

      await browser.page.goto(base);
      expect(userAgent).toBe('PrivateCDP/1');
      expect((await browser.cookies()).some((cookie) => cookie.cookie.includes('browser_token=HttpOnly-value'))).toBe(true);
      await browser.close();
    } finally {
      await controller.close();

      // A browser killed by a signal keeps exitCode null: waiting for its exit again would hang.
      if (processHandle && processHandle.exitCode === null && processHandle.signalCode === null) {
        const exited = new Promise<void>((resolve) => processHandle!.once('exit', () => resolve()));

        processHandle.kill();
        await exited;
      }

      await rm(profile, { recursive: true, force: true, maxRetries: 10, retryDelay: 100 });
    }
  }, 30000);
});
