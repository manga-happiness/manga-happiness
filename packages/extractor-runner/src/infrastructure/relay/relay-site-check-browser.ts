import { SourceError } from '@manga-happiness/extractor-sdk';
import type { SessionCookieInput } from '@manga-happiness/extractor-sdk';
import type { SiteCheckBrowser } from '@manga-happiness/source-runtime';
import type { DeliveryFiles } from '../deliveries/delivery-files.js';
import type { BackendRelay } from './backend-relay.js';
import type { RelayPage } from './relay-page.js';

/** A browser of a challenge solver, driven through the backend and a solver process. */
export class RelaySiteCheckBrowser implements SiteCheckBrowser {
  private readonly listeners = new Set<(reason: SourceError) => void>();
  private lost: SourceError | undefined;
  private closed = false;

  constructor(
    private readonly relay: BackendRelay,
    private readonly deliveries: DeliveryFiles,
    private readonly id: string,
    readonly userAgent: string,
    readonly page: RelayPage,
  ) {}

  async cookies(): Promise<SessionCookieInput[]> {
    const { delivery } = await this.relay.call(this.id, { action: 'cookies' });

    if (!delivery) {
      throw new SourceError('INVALID_RESPONSE', 'Browser cookies are unavailable');
    }

    return this.deliveries.take(delivery);
  }

  onLost(listener: (reason: SourceError) => void): () => void {
    if (this.lost) {
      listener(this.lost);
    } else {
      this.listeners.add(listener);
    }

    return () => this.listeners.delete(listener);
  }

  async close(): Promise<void> {
    if (!this.closed) {
      this.closed = true;
      this.relay.close(this.id);
    }
  }

  /** The browser ended by itself, for [reason]. */
  lose(reason: SourceError): void {
    if (this.lost || this.closed) {
      return;
    }

    this.lost = reason;

    for (const listener of this.listeners) {
      listener(reason);
    }

    this.listeners.clear();
  }
}
