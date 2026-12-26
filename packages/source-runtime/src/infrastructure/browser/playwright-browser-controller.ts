import type { Cookie, Page as PlaywrightPage, Browser, BrowserContext } from 'playwright';
import { resolve, join, sep } from 'node:path';
import { mkdir, mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { isChallengeInterstitial, SourceError } from '@manga-happiness/extractor-sdk';
import type {
  SessionIdentity,
  BrowserObservation,
  BrowserPage,
  BrowserResponseFilter,
  BrowserResponseObservation,
  JsonValue,
  SessionCookieInput,
} from '@manga-happiness/extractor-sdk';
import { BrowserResponseMonitor } from './browser-response-monitor.js';
import { evaluateInPage } from './page-evaluation.js';
import { browserCookieInput } from './browser-cookies.js';
import type { RuntimeBrowser } from '../../application/ports/runtime-browser.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';
import { assertPrivateCdpEndpoint } from './cdp-endpoints.js';
import type { BrowserOpening } from '../../application/models/browser-opening.js';
import { sharedWithBrowser } from '../../domain/services/solver-cookies.js';
import { acceptedLanguages, acceptLanguage } from '../../domain/services/browser-languages.js';
import type { BrowserController } from '../../application/ports/browser-controller.js';
import type { BrowserIdentityBinding } from '../../application/ports/browser-identity-binding.js';

function proxyOptions(identity: SessionIdentity): { server: string; username?: string; password?: string } | undefined {
  if (!identity.proxy) {
    return undefined;
  }

  const url = new URL(identity.proxy);

  return {
    server: `${url.protocol}//${url.host}`,
    ...(url.username ? { username: decodeURIComponent(url.username) } : {}),
    ...(url.password ? { password: decodeURIComponent(url.password) } : {}),
  };
}

function cookieKey(cookie: Pick<Cookie, 'name' | 'domain' | 'path'>): string {
  return JSON.stringify([cookie.name, cookie.domain, cookie.path]);
}

async function abortable<T>(operation: Promise<T>, signal: AbortSignal | undefined, cancel: (value: T) => Promise<void>): Promise<T> {
  if (!signal) {
    return operation;
  }

  return new Promise<T>((resolve, reject) => {
    const abort = () => reject(signal.reason);

    signal.addEventListener('abort', abort, { once: true });

    if (signal.aborted) {
      abort();
    }

    operation
      .then(
        async (value) => {
          signal.removeEventListener('abort', abort);

          if (signal.aborted) {
            await cancel(value);
            reject(signal.reason);
          } else {
            resolve(value);
          }
        },
        (error) => {
          signal.removeEventListener('abort', abort);
          reject(error);
        },
      )
      .catch(reject);
  });
}

class SourceBrowserPage implements BrowserPage {
  private observers = new Set<(resource: BrowserObservation) => boolean | void | Promise<boolean | void>>();
  private responses: BrowserResponseMonitor;

  constructor(private page: PlaywrightPage) {
    this.responses = new BrowserResponseMonitor(page);
  }

  async initialize(): Promise<void> {
    await this.responses.initialize();
    await this.page.route('**/*', async (route) => {
      const request = route.request();
      const resource = { url: request.url(), resourceType: request.resourceType() };
      let abort = false;

      for (const observer of this.observers) {
        // A relayed observer answers asynchronously; the request waits for its decision.
        if ((await observer(resource)) === true) {
          abort = true;
        }
      }

      if (abort) {
        await route.abort();
      } else {
        await route.continue();
      }
    });
  }

  async goto(url: string, signal?: AbortSignal): Promise<void> {
    signal?.throwIfAborted();
    const abort = () => {
      void this.page.close().catch(() => {});
    };

    signal?.addEventListener('abort', abort, { once: true });

    try {
      await this.page.goto(url, { waitUntil: 'domcontentloaded' });
      signal?.throwIfAborted();
    } catch (error) {
      if (signal?.aborted) {
        throw signal.reason;
      }

      throw error;
    } finally {
      signal?.removeEventListener('abort', abort);
    }
  }

  observeResources(listener: (resource: BrowserObservation) => boolean | void | Promise<boolean | void>): () => void {
    this.observers.add(listener);

    return () => this.observers.delete(listener);
  }

  observeResponses(filter: BrowserResponseFilter, listener: (response: BrowserResponseObservation) => void): () => void {
    return this.responses.observe(filter, listener);
  }

  evaluate<T extends JsonValue>(script: string, argument?: JsonValue, signal?: AbortSignal): Promise<T> {
    return evaluateInPage<T>(this.page, script, argument, signal);
  }

  async imageUrls(): Promise<string[]> {
    return this.page.locator('img').evaluateAll((images) =>
      images.map((image) => {
        const element = image as HTMLImageElement;

        return element.currentSrc || element.src;
      }),
    );
  }
}

class PlaywrightHandle implements RuntimeBrowser {
  readonly sessionId: string;
  readonly generation: number;
  readonly page: BrowserPage;
  private intentional = false;
  private lost = false;
  private listeners = new Set<() => void>();
  private previousCookies = new Map<string, Cookie>();

  constructor(
    private session: RuntimeSession,
    private context: BrowserContext,
    private browser: Browser | undefined,
    private rawPage: PlaywrightPage,
    page: BrowserPage,
    private cleanup: () => Promise<void>,
  ) {
    this.sessionId = session.id;
    this.generation = session.generation;
    this.page = page;
    const lost = () => {
      if (this.intentional || this.lost) {
        return;
      }

      this.lost = true;

      for (const listener of this.listeners) {
        listener();
      }
    };

    context.on('close', lost);
    rawPage.on('close', lost);
    browser?.on('disconnected', lost);
  }

  get closed(): boolean {
    return this.intentional || this.lost || this.rawPage.isClosed();
  }

  async initializeCookies(): Promise<void> {
    this.previousCookies = new Map((await this.context.cookies()).map((cookie) => [cookieKey(cookie), cookie]));
  }

  async cookies(): Promise<SessionCookieInput[]> {
    return (await this.context.cookies()).map(browserCookieInput);
  }

  async showsChallenge(): Promise<boolean> {
    if (this.rawPage.isClosed()) {
      return false;
    }

    const html = await this.rawPage.content().catch(() => '');

    if (isChallengeInterstitial(html)) {
      return true;
    }

    // A rendered Turnstile frame can be interacted with even inside a closed shadow root.
    for (const frame of this.rawPage.frames().filter((frame) => frame.url().startsWith('https://challenges.cloudflare.com/'))) {
      const element = await frame.frameElement().catch(() => undefined);

      try {
        if (await element?.isVisible().catch(() => false)) {
          return true;
        }
      } finally {
        await element?.dispose().catch(() => {});
      }
    }

    return false;
  }

  async syncCookies(): Promise<void> {
    if (this.generation !== this.session.generation) {
      throw new SourceError('STALE_SESSION', 'Browser belongs to an older session identity');
    }

    const current = new Map((await this.context.cookies()).map((cookie) => [cookieKey(cookie), cookie]));

    if (this.generation !== this.session.generation) {
      throw new SourceError('STALE_SESSION', 'Identity changed while reading browser cookies');
    }

    const changed: SessionCookieInput[] = [];

    for (const [key, cookie] of current) {
      if (JSON.stringify(cookie) !== JSON.stringify(this.previousCookies.get(key))) {
        changed.push(browserCookieInput(cookie));
      }
    }

    for (const [key, cookie] of this.previousCookies) {
      if (current.has(key)) {
        continue;
      }

      const input = browserCookieInput(cookie);
      const stored = this.session.jar
        .getCookiesSync(input.url)
        .find((entry) => entry.key === cookie.name && entry.path === cookie.path && entry.value === cookie.value);

      if (stored) {
        changed.push({ url: input.url, cookie: `${input.cookie}; Max-Age=0` });
      }
    }

    if (changed.length) {
      await this.session.installConfiguration(this.session.identity, changed, {
        preserveCookies: true,
        advanceGeneration: false,
      });
    }

    this.previousCookies = current;
  }

  onLost(listener: () => void): () => void {
    this.listeners.add(listener);

    return () => this.listeners.delete(listener);
  }

  async close(): Promise<void> {
    if (this.intentional) {
      return;
    }

    this.intentional = true;

    try {
      await this.context.close();
    } finally {
      await this.browser?.close().catch(() => {});
      await this.cleanup();
    }
  }
}

export class PlaywrightBrowserController implements BrowserController, BrowserIdentityBinding {
  private handles = new Map<string, RuntimeBrowser>();
  private opening = new Map<string, Promise<RuntimeBrowser>>();

  constructor(
    private options: {
      profileDirectory?: string;
      cdpEndpoint?: string;
      headless?: boolean;
      executablePath?: string;
      launchTimeoutMs?: number;
    } = {},
  ) {}

  async open(session: RuntimeSession, signal?: AbortSignal, opening?: Pick<BrowserOpening, 'language'>): Promise<RuntimeBrowser> {
    signal?.throwIfAborted();
    const existing = this.handles.get(session.id);

    if (existing && !existing.closed && existing.generation === session.generation) {
      return existing;
    }

    if (existing) {
      await existing.close();
      this.handles.delete(session.id);
    }

    const pending = this.opening.get(session.id);

    if (pending) {
      return pending;
    }

    const launching = this.launch(session, signal, opening?.language);

    this.opening.set(session.id, launching);

    try {
      const browser = await launching;

      this.handles.set(session.id, browser);

      return browser;
    } finally {
      if (this.opening.get(session.id) === launching) {
        this.opening.delete(session.id);
      }
    }
  }

  /**
   * A browser for an automatic task: headless, with a temporary profile seeded from the session, never
   * shared with verifications and never kept, so whatever the site stores dies with it.
   */
  openAutomatic(session: RuntimeSession, signal?: AbortSignal, opening?: Pick<BrowserOpening, 'language'>): Promise<RuntimeBrowser> {
    return this.launch(session, signal, opening?.language, true);
  }

  private async launch(session: RuntimeSession, signal?: AbortSignal, language?: string, automatic = false): Promise<RuntimeBrowser> {
    if (!/^[A-Za-z0-9_-]{1,128}$/.test(session.id)) {
      throw new SourceError('INVALID_RESPONSE', 'Invalid session profile identifier');
    }

    const generation = session.generation;
    const identity = session.identity;
    const proxy = proxyOptions(identity);
    const settings = {
      userAgent: session.baseUserAgent,
      serviceWorkers: 'block' as const,
      ...(proxy ? { proxy } : {}),
    };
    let context: BrowserContext | undefined;
    let connected: Browser | undefined;
    let cleanup = async () => {};

    try {
      if (this.options.cdpEndpoint && !automatic) {
        await assertPrivateCdpEndpoint(this.options.cdpEndpoint);
        connected = await abortable(
          (await import('playwright')).chromium.connectOverCDP(this.options.cdpEndpoint, {
            timeout: this.options.launchTimeoutMs ?? 30000,
          }),
          signal,
          (browser) => browser.close(),
        );
        context = await abortable(
          connected.newContext({
            ...settings,
            ...(language ? { locale: language, extraHTTPHeaders: { 'accept-language': acceptLanguage(acceptedLanguages(language)) } } : {}),
          }),
          signal,
          (context) => context.close(),
        );
      } else {
        const temporary = automatic || !this.options.profileDirectory;
        const profile = temporary
          ? await mkdtemp(join(tmpdir(), 'manga-happiness-browser-'))
          : join(this.options.profileDirectory!, session.id);

        if (temporary) {
          cleanup = async () => {
            if (!resolve(profile).startsWith(`${resolve(tmpdir())}${sep}manga-happiness-browser-`)) {
              throw new Error('Unexpected temporary browser profile');
            }

            await rm(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 });
          };
        }

        await mkdir(profile, { recursive: true, mode: 0o700 });
        const headless = automatic || (this.options.headless ?? false);
        const executablePath = this.options.executablePath ?? process.env.MANGA_BROWSER_EXECUTABLE;

        context = await abortable(
          (await import('playwright')).chromium.launchPersistentContext(profile, {
            ...settings,
            headless,
            // A Chromium without a window sends the languages without their weights.
            ...(language && headless ? { extraHTTPHeaders: { 'accept-language': acceptLanguage(acceptedLanguages(language)) } } : {}),
            timeout: this.options.launchTimeoutMs ?? 30000,
            // As a Chrome installed in that language; Playwright's `locale` would send the tag alone.
            ...(language ? { args: [`--lang=${language}`, `--accept-lang=${acceptedLanguages(language).join(',')}`] } : {}),
            ...(executablePath ? { executablePath } : {}),
          }),
          signal,
          async (context) => {
            await context.close();
            await cleanup();
          },
        );
      }

      signal?.throwIfAborted();

      if (session.generation !== generation) {
        throw new SourceError('STALE_SESSION', 'Session identity changed while opening Chromium');
      }

      // The runtime jar is authoritative; stale profile cookies must not overwrite it.
      await context.clearCookies();
      const serialized = await session.jar.store.getAllCookies();

      await context.addCookies(
        serialized.flatMap((cookie) => {
          if (!cookie.domain || !cookie.key || cookie.value === undefined || !sharedWithBrowser(session, cookie.key)) {
            return [];
          }

          const expires = cookie.expires instanceof Date ? cookie.expires.getTime() / 1000 : undefined;

          if (expires !== undefined && expires <= Date.now() / 1000) {
            return [];
          }

          return [
            {
              name: cookie.key,
              value: cookie.value,
              domain: cookie.hostOnly ? cookie.domain : `.${cookie.domain.replace(/^\./, '')}`,
              path: cookie.path ?? '/',
              secure: cookie.secure ?? false,
              httpOnly: cookie.httpOnly ?? false,
              ...(expires !== undefined ? { expires } : {}),
              ...(cookie.sameSite
                ? {
                    sameSite: (cookie.sameSite[0]!.toUpperCase() + cookie.sameSite.slice(1)) as 'Lax' | 'Strict' | 'None',
                  }
                : {}),
            },
          ];
        }),
      );
      const rawPage = context.pages()[0] ?? (await context.newPage());
      const page = new SourceBrowserPage(rawPage);

      await page.initialize();
      const handle = new PlaywrightHandle(session, context, connected, rawPage, page, cleanup);

      await handle.initializeCookies();

      return handle;
    } catch (error) {
      await context?.close().catch(() => {});
      await connected?.close().catch(() => {});

      if (!signal?.aborted || context) {
        await cleanup();
      }

      throw error;
    }
  }

  async invalidate(sessionId: string): Promise<void> {
    const pending = this.opening.get(sessionId);

    if (pending) {
      const browser = await pending.catch(() => undefined);

      await browser?.close();
    }

    await this.handles.get(sessionId)?.close();
    this.handles.delete(sessionId);
  }

  async close(): Promise<void> {
    await Promise.all([...this.opening.values()].map((pending) => pending.then((browser) => browser.close()).catch(() => {})));
    await Promise.all([...this.handles.values()].map((browser) => browser.close()));
    this.handles.clear();
  }
}
