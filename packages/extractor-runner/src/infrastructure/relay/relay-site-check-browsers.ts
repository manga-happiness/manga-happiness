import { SourceError } from '@manga-happiness/extractor-sdk';
import { LEVEL_1_5 } from '@manga-happiness/runtime-protocol';
import type { RuntimeSession, SiteCheckBrowsers, SiteCheckOpening } from '@manga-happiness/source-runtime';
import type { DeliveryFiles } from '../deliveries/delivery-files.js';
import type { BackendRelay } from './backend-relay.js';
import { prepareSolverIdentity } from './proxy-identity.js';
import { RelayPage } from './relay-page.js';
import { RelaySiteCheckBrowser } from './relay-site-check-browser.js';

/**
 * The browsers of the challenge solvers that pass checks of a site, through the backend's solver queue. The backend owns
 * the list and picks the next one; the session's cookies go, and the browser's come back, only as one-use delivery files.
 */
export class RelaySiteCheckBrowsers implements SiteCheckBrowsers {
  constructor(
    private readonly relay: BackendRelay,
    private readonly deliveries: DeliveryFiles,
    private readonly now: () => number = Date.now,
  ) {}

  get available(): boolean {
    return this.relay.supports(LEVEL_1_5);
  }

  async open(session: RuntimeSession, opening: SiteCheckOpening, signal: AbortSignal): ReturnType<SiteCheckBrowsers['open']> {
    const timeoutMs = Math.min(3600000, Math.max(1000, opening.timeoutMs));
    const seed = await this.seed(session);
    // The browser can end while the open call is still answering, before its object exists.
    const opened: { browser?: RelaySiteCheckBrowser; ended?: SourceError } = {};
    const { browser, solver, userAgent } = await this.relay
      .openBrowser(
        {
          sourceId: session.scope.sourceId,
          sessionId: session.id,
          sessionGeneration: session.generation,
          url: opening.url,
          identity: prepareSolverIdentity(session.identity),
          human: false,
          timeoutMs,
          seed,
          ...(opening.language ? { language: opening.language } : {}),
          siteCheck: true,
          exclude: [...opening.exclude],
          wait: opening.wait.wait,
          ...(opening.wait.wait === 'interactive' && opening.wait.deadline !== undefined ? { deadline: opening.wait.deadline } : {}),
        },
        {
          observation: () => {},
          closed: (lost, _delivery, reason) => {
            if (lost) {
              opened.ended = reason ?? new SourceError('BROWSER_LOST', 'The solver lost its browser');
              opened.browser?.lose(opened.ended);
            }
          },
        },
        signal,
      )
      .finally(() => this.deliveries.discard(seed).catch(() => {}));

    if (!solver || !userAgent) {
      this.relay.close(browser);

      throw new SourceError('BROWSER_FAILED', 'The browser of the solver did not say how it presents itself');
    }

    opened.browser = new RelaySiteCheckBrowser(
      this.relay,
      this.deliveries,
      browser,
      userAgent,
      new RelayPage(this.relay, browser, this.now() + timeoutMs, this.now),
    );

    if (opened.ended) {
      opened.browser.lose(opened.ended);
    }

    return { solver, browser: opened.browser };
  }

  /** Every cookie of the session: the solver process leaves out those that do not work with its browser. */
  private async seed(session: RuntimeSession): Promise<string> {
    const stored = await session.jar.store.getAllCookies();

    return this.deliveries.write(
      stored.flatMap((cookie) =>
        cookie.domain && cookie.key
          ? [{ url: `${cookie.secure ? 'https' : 'http'}://${cookie.domain}${cookie.path ?? '/'}`, cookie: cookie.toString() }]
          : [],
      ),
    );
  }
}
