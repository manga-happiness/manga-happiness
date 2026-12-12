import type { BrowserObservation, BrowserPage, BrowserResponseFilter, BrowserResponseObservation } from '@manga-happiness/extractor-sdk';
import type { BrowserObservationMessage } from '@manga-happiness/runtime-protocol';
import type { BackendRelay } from './backend-relay.js';

type ResourceListener = (resource: BrowserObservation, decision?: string) => boolean | void;

/**
 * A page of a browser in a solver process. A resource observer that answers synchronously decides
 * at once; one that forwards the observation elsewhere answers later through `decide`.
 */
export class RelayPage implements BrowserPage {
  private next = 1;
  private resources = new Map<string, ResourceListener>();
  private responses = new Map<string, (response: BrowserResponseObservation) => void>();

  constructor(
    private readonly relay: BackendRelay,
    private readonly browser: string,
  ) {}

  async goto(url: string, signal?: AbortSignal): Promise<void> {
    await this.relay.call(this.browser, { action: 'goto', url }, signal);
  }

  async imageUrls(): Promise<string[]> {
    return (await this.relay.call(this.browser, { action: 'imageUrls' })).urls ?? [];
  }

  observeResources(listener: ResourceListener): () => void {
    const observer = String(this.next++);

    this.resources.set(observer, listener);
    void this.relay.call(this.browser, { action: 'observeResources', observer }).catch(() => {});

    return () => this.stop(observer);
  }

  observeResponses(filter: BrowserResponseFilter, listener: (response: BrowserResponseObservation) => void): () => void {
    const observer = String(this.next++);

    this.responses.set(observer, listener);
    void this.relay.call(this.browser, { action: 'observeResponses', observer, filter: { ...filter } }).catch(() => {});

    return () => this.stop(observer);
  }

  decide(decision: string, abort: boolean): void {
    this.relay.decide(this.browser, decision, abort);
  }

  /** Delivers one observation of the solver's page to its listener. */
  observe(observer: string, observation: BrowserObservationMessage, decision?: string): void {
    if (observation.kind === 'resource') {
      const listener = this.resources.get(observer);

      if (!listener) {
        if (decision) {
          this.decide(decision, false);
        }

        return;
      }

      const answer = listener({ url: observation.url, resourceType: observation.resourceType }, decision);

      if (decision && typeof answer === 'boolean') {
        this.decide(decision, answer);
      }

      return;
    }

    const response: Record<string, unknown> = { ...observation };

    delete response.kind;
    this.responses.get(observer)?.(response as unknown as BrowserResponseObservation);
  }

  private stop(observer: string): void {
    if (this.resources.delete(observer) || this.responses.delete(observer)) {
      void this.relay.call(this.browser, { action: 'unobserve', observer }).catch(() => {});
    }
  }
}
