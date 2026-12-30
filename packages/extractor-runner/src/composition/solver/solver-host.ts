import { randomUUID } from 'node:crypto';
import type { Readable } from 'node:stream';
import { CONTRACT_LEVELS, EVALUATE_FAILURES, validateMessage, welcomeLevel } from '@manga-happiness/runtime-protocol';
import { SourceError } from '@manga-happiness/extractor-sdk';
import type {
  BrowserCall,
  BrowserCallResult,
  ContractLevel,
  EvaluateFailure,
  SolverIdentity,
  SolverDownMessage,
  SolverRequestMessage,
  SolverSettings,
  SolverUpMessage,
} from '@manga-happiness/runtime-protocol';
import {
  chromiumUserAgent,
  FlareSolverrClient,
  InMemorySessionStore,
  networkKeyForProxy,
  PlaywrightBrowserController,
  SessionManager,
  TrawlClient,
} from '@manga-happiness/source-runtime';
import type { RuntimeBrowser, RuntimeSession, SiteCheckBrowser } from '@manga-happiness/source-runtime';
import { FrameDecoder } from '../stdio/frame-decoder.js';
import type { ProtocolOutput } from '../stdio/protocol-output.js';
import { DeliveryFiles } from '../../infrastructure/deliveries/delivery-files.js';
import { runtimeIdentity } from '../../infrastructure/relay/proxy-identity.js';
import { VirtualDisplay } from '../../infrastructure/display/virtual-display.js';
import { publicError } from '../../domain/services/public-error.js';
import { RunnerError } from '../../domain/models/runtime/runner-error.js';

interface OpenBrowser {
  handle: RuntimeBrowser;
  controller: PlaywrightBrowserController;
  display?: VirtualDisplay;
  observers: Map<string, () => void>;
}

/** A request for the browser of a challenge solver, which this process drives instead of a Chromium of its own. */
type ServiceBrowser = Extract<SolverRequestMessage, { of: 'open-browser'; service: string }>;

/** How long a held browser request waits for the source's decision before it continues. */
const DECISION_TIMEOUT_MS = 5000;
/** How long closing the browser of a solver holds its slot. */
const CHECK_CLOSE_MS = 3000;

/**
 * The solver process: the client of the challenge solvers and of their browsers, Chromium, the virtual display and human
 * recovery. It
 * never loads source code; the backend relays the runner's page calls to it, and cookies and delivered pages come in
 * and go out only as one-use delivery files of the runtime volume.
 */
export class SolverHost {
  private readonly decoder = new FrameDecoder();
  private readonly deliveries: DeliveryFiles;
  private level?: ContractLevel;
  private settings?: SolverSettings;
  private browsers = new Map<string, OpenBrowser>();
  /** Browsers of challenge solvers, in which a source passes a check of its site (since level 1.5). */
  private checks = new Map<string, SiteCheckBrowser>();
  private decisions = new Map<string, (abort: boolean) => void>();
  private heartbeat?: ReturnType<typeof setInterval>;
  private ended = false;

  constructor(
    private readonly options: {
      input: Readable;
      output: ProtocolOutput;
      version: string;
      runtimeDirectory: string;
      log: (line: string) => void;
      exit: (code: number) => void;
      /** Runs Chromium without a window when no display is needed (tests, collection). */
      headless?: boolean;
    },
  ) {
    this.deliveries = new DeliveryFiles(options.runtimeDirectory);
  }

  start(): void {
    this.options.input.on('data', (data: Buffer) => this.receive(data));
    this.options.input.on('end', () => void this.end(0));
    this.options.input.on('error', () => void this.end(1));
    this.send({ t: 'hello', role: 'solver', version: this.options.version, contract: [...CONTRACT_LEVELS] });
  }

  private receive(data: Buffer): void {
    let frames: unknown[];

    try {
      frames = this.decoder.push(data);
    } catch {
      this.options.log('Backend frame outside the protocol format; ending the solver');
      void this.end(1);

      return;
    }

    for (const frame of frames) {
      let message: SolverDownMessage;

      try {
        message = validateMessage<SolverDownMessage>(this.level ?? welcomeLevel(frame), 'solver', 'down', frame);
      } catch {
        this.options.log('Backend message outside the agreed contract was refused');

        if (!this.level) {
          void this.end(1);

          return;
        }

        continue;
      }

      if (message.t === 'welcome') {
        this.level = message.level;

        if (message.settings) {
          this.settings = message.settings;
        }

        this.heartbeat = setInterval(
          () =>
            this.send({
              t: 'heartbeat',
              at: Date.now(),
              rss: process.memoryUsage.rss(),
              operations: this.browsers.size + this.checks.size,
            }),
          1000,
        );
        this.send({ t: 'ready' });
      } else if (message.t === 'browser-decision') {
        this.decisions.get(message.decision)?.(message.abort);
      } else if (this.level) {
        void this.request(message);
      }
    }
  }

  private async request(message: SolverRequestMessage): Promise<void> {
    try {
      const data = await this.answer(message);

      this.send({ t: 'reply', rid: message.rid, of: message.of, data });
    } catch (error) {
      this.send({ t: 'error', rid: message.rid, error: publicError(error) });
    }
  }

  private async answer(message: SolverRequestMessage) {
    switch (message.of) {
      case 'solve':
        return this.solve(message);
      case 'open-browser':
        return 'service' in message ? this.openCheck(message) : this.open(message);
      case 'browser':
        return this.call(message.browser, message.request);
      case 'close-browser':
        return this.close(message.browser, message.collectCookies);
      case 'user-agent':
        return this.userAgent();
      case 'deliver-page':
        return this.deliverPage(message);
    }
  }

  /**
   * Asked only by a backend from before level 1.4, whose sources all share one User-Agent: FlareSolverr's own, or this
   * process's Chromium when FlareSolverr is not configured or does not answer.
   */
  private async userAgent(): Promise<{ userAgent: string; origin: 'flaresolverr' | 'browser' }> {
    if (this.settings?.flareSolverrUrl) {
      try {
        const solver = new FlareSolverrClient({
          endpoint: this.settings.flareSolverrUrl,
          networkKey: 'direct',
          timeoutMs: this.settings.flareSolverrTimeoutMs,
        });

        return { userAgent: await solver.userAgent(), origin: 'flaresolverr' };
      } catch {
        this.options.log("FlareSolverr did not report its User-Agent; using the challenge browser's");
      }
    }

    return { userAgent: await chromiumUserAgent(), origin: 'browser' };
  }

  /**
   * A fresh session per request, with the identity and cookies the runner sends now: the runner's session may
   * have adopted another User-Agent (a FlareSolverr solution's) since an earlier request of the same source, and
   * reusing that session would refuse the new identity.
   */
  private async session(sourceId: string, solverIdentity: SolverIdentity, seed?: string): Promise<RuntimeSession> {
    const identity = runtimeIdentity(solverIdentity);
    const session = await new SessionManager(new InMemorySessionStore()).open(
      { sourceId, accountId: 'solver', networkKey: networkKeyForProxy(identity.proxy) },
      { identity },
    );

    if (seed) {
      await session.installConfiguration(identity, await this.deliveries.take(seed), { preserveCookies: false, advanceGeneration: false });
    }

    return session;
  }

  /** The solver a request names (since level 1.4), or the one of the handshake. */
  private client(session: RuntimeSession, message: { endpoint?: string; timeoutMs: number }): FlareSolverrClient {
    const endpoint = message.endpoint ?? this.settings?.flareSolverrUrl;

    if (!endpoint) {
      throw new RunnerError('CHALLENGE_SOLVER_UNAVAILABLE', 503, 'No challenge solver is configured');
    }

    return new FlareSolverrClient({
      endpoint,
      networkKey: session.scope.networkKey,
      timeoutMs: Math.min(this.settings?.flareSolverrTimeoutMs ?? message.timeoutMs, message.timeoutMs),
    });
  }

  private async deliverPage(message: Extract<SolverRequestMessage, { of: 'deliver-page' }>) {
    const session = await this.session(message.sourceId, message.identity, message.seed);
    const page = await this.client(session, message).page(session, message);

    return { page: await this.deliveries.writePage(page), delivery: await this.deliveries.write(page.cookies) };
  }

  private async solve(message: Extract<SolverRequestMessage, { of: 'solve' }>) {
    const session = await this.session(message.sourceId, message.identity, message.seed);
    const solver = this.client(session, message);
    const result = await solver.solve(session, { interventionId: 'solver', url: message.url, timeoutMs: message.timeoutMs });

    return {
      userAgent: result.userAgent,
      delivery: await this.deliveries.write(result.cookies),
      ...(result.challenge !== undefined ? { challenge: result.challenge } : {}),
    };
  }

  /** The browser starts with the cookies of the source's session that work with it, and closes at the end of its time. */
  private async openCheck(message: ServiceBrowser) {
    const session = await this.session(message.sourceId, message.identity, message.seed);
    const browser = await new TrawlClient({ endpoint: message.endpoint }).open(session, {
      url: message.url,
      timeoutMs: message.timeoutMs,
    });

    this.checks.set(message.browser, browser);
    browser.onLost(() => {
      if (this.checks.delete(message.browser)) {
        void browser.close();
        this.send({ t: 'browser-lost', browser: message.browser });
      }
    });

    return { browser: message.browser, vnc: false, userAgent: browser.userAgent };
  }

  private async callCheck(browser: SiteCheckBrowser, call: BrowserCall): Promise<BrowserCallResult> {
    const { page } = browser;

    switch (call.action) {
      case 'goto':
        await page.goto(call.url);

        return {};
      case 'evaluate':
        return this.evaluate(page, call);
      case 'pass':
        return { passed: await page.pass(call.check, AbortSignal.timeout(call.timeoutMs)) };
      case 'cookies':
        return { delivery: await this.deliveries.write(await browser.cookies()) };
      default:
        throw new RunnerError('UNSUPPORTED_CAPABILITY', 422, 'The browser of a solver cannot do it');
    }
  }

  private async open(message: Exclude<Extract<SolverRequestMessage, { of: 'open-browser' }>, ServiceBrowser>) {
    const display =
      message.human && !this.options.headless
        ? await VirtualDisplay.start(this.options.runtimeDirectory, message.browser, this.options.log)
        : undefined;

    if (message.human && !display) {
      throw new RunnerError('BROWSER_UNAVAILABLE', 503, 'The solver could not provide a remote verification display');
    }

    if (display) {
      process.env.DISPLAY = display.display;
    }

    // A disposable profile: the runner's CookieJar is authoritative and seeds every browser.
    const controller = new PlaywrightBrowserController({ headless: this.options.headless ?? !display });

    try {
      const session = await this.session(message.sourceId, message.identity, message.seed);
      const handle = await controller.open(session, AbortSignal.timeout(60000), {
        ...(message.language ? { language: message.language } : {}),
      });

      this.browsers.set(message.browser, { handle, controller, observers: new Map(), ...(display ? { display } : {}) });
      handle.onLost(() => {
        if (this.browsers.delete(message.browser)) {
          void display?.stop();
          this.send({ t: 'browser-lost', browser: message.browser });
        }
      });

      return { browser: message.browser, vnc: Boolean(display) };
    } catch (error) {
      await display?.stop();

      throw error;
    }
  }

  private async call(id: string, call: BrowserCall): Promise<BrowserCallResult> {
    const check = this.checks.get(id);

    if (check) {
      return this.callCheck(check, call);
    }

    const browser = this.browsers.get(id);

    if (!browser) {
      throw new RunnerError('BROWSER_LOST', 409, 'The browser is no longer open');
    }

    const page = browser.handle.page;

    switch (call.action) {
      case 'goto':
        await page.goto(call.url);

        return {};
      case 'imageUrls':
        return { urls: await page.imageUrls() };
      case 'observeResources':
        browser.observers.set(
          call.observer,
          (
            page.observeResources as unknown as (
              listener: (resource: { url: string; resourceType: string }) => Promise<boolean>,
            ) => () => void
          ).call(page, (resource) => this.decide(id, call.observer, resource)),
        );

        return {};
      case 'observeResponses':
        if (!page.observeResponses) {
          throw new RunnerError('UNSUPPORTED_CAPABILITY', 422, 'Response observation is unavailable');
        }

        browser.observers.set(
          call.observer,
          page.observeResponses(call.filter, (response) =>
            this.send({ t: 'browser-observation', browser: id, observer: call.observer, observation: { kind: 'response', ...response } }),
          ),
        );

        return {};
      case 'unobserve':
        browser.observers.get(call.observer)?.();
        browser.observers.delete(call.observer);

        return {};
      case 'cookies':
        return { delivery: await this.deliveries.write(await browser.handle.cookies()) };
      case 'challenge':
        return { challenge: await browser.handle.showsChallenge() };
      case 'evaluate':
        return this.evaluate(page, call);
      case 'pass':
        throw new RunnerError('UNSUPPORTED_CAPABILITY', 422, 'Only the browser of a solver passes checks of a site');
    }
  }

  /**
   * Evaluates a source script in the page's main world within [call]'s time. A failure of the script answers
   * its reason only: the page's own error text never leaves this process.
   */
  private async evaluate(
    page: Pick<RuntimeBrowser['page'], 'evaluate'>,
    call: Extract<BrowserCall, { action: 'evaluate' }>,
  ): Promise<BrowserCallResult> {
    if (!page.evaluate) {
      throw new RunnerError('UNSUPPORTED_CAPABILITY', 422, 'Page scripts are unavailable');
    }

    try {
      return { value: await page.evaluate(call.script, call.argument, AbortSignal.timeout(call.timeoutMs)) };
    } catch (error) {
      const reason = error instanceof SourceError && error.code === 'BROWSER_FAILED' ? error.details.reason : undefined;

      if (typeof reason === 'string' && (EVALUATE_FAILURES as readonly string[]).includes(reason)) {
        return { failure: reason as EvaluateFailure };
      }

      throw error;
    }
  }

  /** Holds a browser request until the source decides through the backend, or the wait ends. */
  private decide(browser: string, observer: string, resource: { url: string; resourceType: string }): Promise<boolean> {
    const decision = randomUUID();

    return new Promise<boolean>((done) => {
      const timer = setTimeout(() => finish(false), DECISION_TIMEOUT_MS);
      const finish = (abort: boolean) => {
        clearTimeout(timer);
        this.decisions.delete(decision);
        done(abort);
      };

      this.decisions.set(decision, finish);
      this.send({ t: 'browser-observation', browser, observer, observation: { kind: 'resource', ...resource }, decision });
    });
  }

  private async close(id: string, collectCookies: boolean) {
    const check = this.checks.get(id);

    if (check) {
      this.checks.delete(id);
      // A call nobody waits for may hold the session a while longer: it closes on its own, without holding the slot.
      await Promise.race([check.close(), new Promise((resolve) => setTimeout(resolve, CHECK_CLOSE_MS).unref())]);

      return { browser: id, delivery: null };
    }

    const browser = this.browsers.get(id);

    this.browsers.delete(id);

    if (!browser) {
      return { browser: id, delivery: null };
    }

    try {
      const delivery = collectCookies ? await this.deliveries.write(await browser.handle.cookies()) : null;

      return { browser: id, delivery };
    } finally {
      for (const stop of browser.observers.values()) {
        stop();
      }

      await browser.handle.close().catch(() => {});
      await browser.display?.stop();
    }
  }

  private send(message: SolverUpMessage): void {
    if (!this.ended) {
      this.options.output.send(message);
    }
  }

  private async end(code: number): Promise<void> {
    if (this.ended) {
      return;
    }

    this.ended = true;
    clearInterval(this.heartbeat);

    await Promise.all([...this.checks.keys(), ...this.browsers.keys()].map((id) => this.close(id, false).catch(() => {})));

    this.options.exit(code);
  }
}
