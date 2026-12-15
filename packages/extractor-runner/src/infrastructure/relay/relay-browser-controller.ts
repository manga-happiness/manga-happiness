import { SourceError } from '@manga-happiness/extractor-sdk';
import type {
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
  private browsers = new Map<string, RelayBrowser>();

  constructor(
    private readonly relay: BackendRelay,
    private readonly deliveries: DeliveryFiles,
  ) {}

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
    const stored = await session.jar.store.getAllCookies();
    const seed = await this.deliveries.write(
      stored.flatMap((cookie) =>
        cookie.domain && cookie.key
          ? [
              {
                url: `${cookie.secure ? 'https' : 'http'}://${cookie.domain.replace(/^\./, '')}${cookie.path ?? '/'}`,
                cookie: cookie.toString(),
              },
            ]
          : [],
      ),
    );
    const identity = session.identity;
    // Events can arrive while the open call is still answering, before both objects exist.
    const opened: { browser?: RelayBrowser; page?: RelayPage } = {};
    const id = await this.relay
      .openBrowser(
        {
          sourceId: session.scope.sourceId,
          sessionId: session.id,
          sessionGeneration: session.generation,
          interventionId: opening.interventionId,
          url: opening.url,
          identity: prepareSolverIdentity(identity),
          human: true,
          timeoutMs: Math.min(3600000, Math.max(1000, opening.timeoutMs)),
          seed,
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

    opened.page = new RelayPage(this.relay, id);
    opened.browser = new RelayBrowser(this.relay, this.deliveries, session, id, opened.page);
    this.browsers.set(session.id, opened.browser);

    return opened.browser;
  }

  async invalidate(sessionId: string): Promise<void> {
    const browser = this.browsers.get(sessionId);

    this.browsers.delete(sessionId);
    await browser?.close();
  }
}
