import { SourceError } from '@manga-happiness/extractor-sdk';
import type { SessionCookieInput } from '@manga-happiness/extractor-sdk';
import type { RuntimeBrowser, RuntimeSession } from '@manga-happiness/source-runtime';
import type { BackendRelay } from './backend-relay.js';
import type { RelayPage } from './relay-page.js';
import type { DeliveryFiles } from '../deliveries/delivery-files.js';

/** A browser living in a solver process; the runner stays the only writer of the CookieJar. */
export class RelayBrowser implements RuntimeBrowser {
  readonly sessionId: string;
  readonly generation: number;
  private ended = false;
  private listeners = new Set<() => void>();

  constructor(
    private readonly relay: BackendRelay,
    private readonly deliveries: DeliveryFiles,
    private readonly session: RuntimeSession,
    readonly id: string,
    readonly page: RelayPage,
  ) {
    this.sessionId = session.id;
    this.generation = session.generation;
  }

  get closed(): boolean {
    return this.ended;
  }

  async cookies(): Promise<SessionCookieInput[]> {
    const { delivery } = await this.relay.call(this.id, { action: 'cookies' });

    if (!delivery) {
      throw new SourceError('INVALID_RESPONSE', 'Browser cookies are unavailable');
    }

    return this.deliveries.take(delivery);
  }

  async showsChallenge(): Promise<boolean> {
    return (await this.relay.call(this.id, { action: 'challenge' })).challenge === true;
  }

  async syncCookies(): Promise<void> {
    if (this.generation !== this.session.generation) {
      throw new SourceError('STALE_SESSION', 'Browser belongs to an older session identity');
    }

    const cookies = await this.cookies();

    if (this.generation !== this.session.generation) {
      throw new SourceError('STALE_SESSION', 'Identity changed while reading browser cookies');
    }

    if (cookies.length) {
      await this.session.installConfiguration(this.session.identity, cookies, { preserveCookies: true, advanceGeneration: false });
    }
  }

  onLost(listener: () => void): () => void {
    this.listeners.add(listener);

    return () => this.listeners.delete(listener);
  }

  async close(): Promise<void> {
    if (!this.ended) {
      this.ended = true;
      this.relay.close(this.id);
    }
  }

  /** The solver reported the browser closed; an unexpected end is a lost browser. */
  ended_(lost: boolean): void {
    const wasOpen = !this.ended;

    this.ended = true;

    if (lost && wasOpen) {
      for (const listener of this.listeners) {
        listener();
      }
    }
  }
}
