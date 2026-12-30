import { SourceError } from '@manga-happiness/extractor-sdk';
import { LEVEL_1_2, LEVEL_1_3 } from '@manga-happiness/runtime-protocol';
import { sharedWithBrowser } from '@manga-happiness/source-runtime';
import type {
  AutomaticBrowserOpening,
  BrowserController,
  BrowserIdentityBinding,
  BrowserOpening,
  RuntimeBrowser,
  RuntimeSession,
} from '@manga-happiness/source-runtime';
import type { BackendRelay } from './backend-relay.js';
import { prepareSolverIdentity } from './proxy-identity.js';
import { RelayBrowser } from './relay-browser.js';
import { RelayPage } from './relay-page.js';
import type { DeliveryFiles } from '../deliveries/delivery-files.js';
import { remoteDisplayAvailable } from '../display/remote-display-available.js';

/** Opens intervention browsers in a solver process through the backend. */
export class RelayBrowserController implements BrowserController, BrowserIdentityBinding {
  readonly humanAvailable = remoteDisplayAvailable();
  /** Automatic browsers wait for their slot in the backend's solver queue. */
  readonly queuesAutomatic = true;
  private browsers = new Map<string, RelayBrowser>();

  constructor(
    private readonly relay: BackendRelay,
    private readonly deliveries: DeliveryFiles,
    private readonly now: () => number = Date.now,
  ) {}

  /**
   * The browser of an automatic task (since level 1.2): it waits in the backend's solver queue by the
   * operation's wait class, opens without display or intervention and never hands its cookies back.
   */
  async openAutomatic(session: RuntimeSession, signal?: AbortSignal, opening?: AutomaticBrowserOpening): Promise<RuntimeBrowser> {
    if (!opening) {
      throw new SourceError('INVALID_ARGUMENT', 'An automatic browser needs its task');
    }

    if (!this.relay.supports(LEVEL_1_2)) {
      throw new SourceError('BROWSER_UNAVAILABLE', 'The backend cannot open automatic browsers');
    }

    const seed = await this.seed(session);
    const deadline = this.now() + opening.timeoutMs;
    const opened: { browser?: RelayBrowser; page?: RelayPage } = {};
    const { browser: id } = await this.relay
      .openBrowser(
        {
          sourceId: session.scope.sourceId,
          sessionId: session.id,
          sessionGeneration: session.generation,
          url: opening.url,
          identity: this.identity(session),
          human: false,
          timeoutMs: Math.min(3600000, Math.max(1000, opening.timeoutMs)),
          seed,
          ...this.language(opening),
          wait: opening.wait.wait,
          ...(opening.wait.wait === 'interactive' && opening.wait.deadline !== undefined ? { deadline: opening.wait.deadline } : {}),
        },
        {
          observation: (observer, observation, decision) => opened.page?.observe(observer, observation, decision),
          closed: (lost) => opened.browser?.ended_(lost),
        },
        signal,
      )
      .finally(() => this.deliveries.discard(seed).catch(() => {}));

    opened.page = new RelayPage(this.relay, id, deadline, this.now);
    opened.browser = new RelayBrowser(this.relay, this.deliveries, session, id, opened.page);

    return opened.browser;
  }

  async open(session: RuntimeSession, signal?: AbortSignal, opening?: BrowserOpening): Promise<RuntimeBrowser> {
    if (!this.humanAvailable) {
      throw new SourceError('BROWSER_UNAVAILABLE', 'The host has no remote verification display');
    }

    if (!opening) {
      throw new SourceError('BROWSER_LOST', 'A relayed browser needs its intervention');
    }

    const existing = this.browsers.get(session.id);

    if (existing && !existing.closed && existing.generation === session.generation) {
      return existing;
    }

    await existing?.close();
    const seed = await this.seed(session);
    // Events can arrive while the open call is still answering, before both objects exist.
    const opened: { browser?: RelayBrowser; page?: RelayPage } = {};
    const { browser: id } = await this.relay
      .openBrowser(
        {
          sourceId: session.scope.sourceId,
          sessionId: session.id,
          sessionGeneration: session.generation,
          interventionId: opening.interventionId,
          url: opening.url,
          identity: this.identity(session),
          human: true,
          timeoutMs: Math.min(3600000, Math.max(1000, opening.timeoutMs)),
          seed,
          ...this.language(opening),
        },
        {
          observation: (observer, observation, decision) => opened.page?.observe(observer, observation, decision),
          closed: (lost) => {
            opened.browser?.ended_(lost);

            if (this.browsers.get(session.id) === opened.browser) {
              this.browsers.delete(session.id);
            }
          },
        },
        signal,
      )
      .finally(() => this.deliveries.discard(seed).catch(() => {}));

    opened.page = new RelayPage(this.relay, id, this.now() + opening.timeoutMs, this.now);
    opened.browser = new RelayBrowser(this.relay, this.deliveries, session, id, opened.page);
    this.browsers.set(session.id, opened.browser);

    return opened.browser;
  }

  /** The identity a browser presents: never the User-Agent of a solver, whose engine may be another. */
  private identity(session: RuntimeSession) {
    return prepareSolverIdentity({ ...session.identity, userAgent: session.baseUserAgent });
  }

  /** The language the browser opens in, which only level 1.3 can name. */
  private language(opening: { language?: string }): { language?: string } {
    return opening.language && this.relay.supports(LEVEL_1_3) ? { language: opening.language } : {};
  }

  /** A one-use delivery file with the session's cookies, which the browser starts with. */
  private async seed(session: RuntimeSession): Promise<string> {
    const stored = await session.jar.store.getAllCookies();

    return this.deliveries.write(
      stored.flatMap((cookie) =>
        cookie.domain && cookie.key && sharedWithBrowser(session, cookie.key)
          ? [
              {
                url: `${cookie.secure ? 'https' : 'http'}://${cookie.domain.replace(/^\./, '')}${cookie.path ?? '/'}`,
                cookie: cookie.toString(),
              },
            ]
          : [],
      ),
    );
  }

  async invalidate(sessionId: string): Promise<void> {
    const browser = this.browsers.get(sessionId);

    this.browsers.delete(sessionId);
    await browser?.close();
  }
}
