import { SourceError } from '@manga-happiness/extractor-sdk';
import type {
  BrowserObservation,
  BrowserPage,
  BrowserResponseFilter,
  BrowserResponseObservation,
  JsonValue,
} from '@manga-happiness/extractor-sdk';
import type { SiteCheck } from '@manga-happiness/extractor-sdk';
import { EVALUATE_ARGUMENT_MAX_BYTES, EVALUATE_SCRIPT_MAX_BYTES, LEVEL_1_2 } from '@manga-happiness/runtime-protocol';
import type { BrowserObservationMessage, SiteCheckName } from '@manga-happiness/runtime-protocol';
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
    /** When the task or verification this page serves ends (epoch milliseconds); bounds every `evaluate`. */
    private readonly deadline: number = Number.POSITIVE_INFINITY,
    private readonly now: () => number = Date.now,
  ) {}

  async goto(url: string, signal?: AbortSignal): Promise<void> {
    await this.relay.call(this.browser, { action: 'goto', url }, signal);
  }

  async imageUrls(): Promise<string[]> {
    return (await this.relay.call(this.browser, { action: 'imageUrls' })).urls ?? [];
  }

  /** Since level 1.2: the solver evaluates the script within what is left of the task or verification. */
  async evaluate<T extends JsonValue>(script: string, argument?: JsonValue, signal?: AbortSignal): Promise<T> {
    if (!this.relay.supports(LEVEL_1_2)) {
      throw new SourceError('BROWSER_UNAVAILABLE', 'The backend cannot evaluate page scripts');
    }

    const size = (text: string) => new TextEncoder().encode(text).byteLength;
    const encoded = argument === undefined ? undefined : JSON.stringify(argument);

    if (
      !script.trim() ||
      size(script) > EVALUATE_SCRIPT_MAX_BYTES ||
      (encoded !== undefined && size(encoded) > EVALUATE_ARGUMENT_MAX_BYTES)
    ) {
      throw new SourceError('INVALID_ARGUMENT', 'The page script or its argument is empty or too large');
    }

    const remaining = this.deadline - this.now();

    if (remaining < 1) {
      throw new SourceError('BROWSER_FAILED', 'No time is left for the page script', { reason: 'TIMEOUT' });
    }

    const result = await this.relay.call(
      this.browser,
      {
        action: 'evaluate',
        script,
        ...(argument !== undefined ? { argument } : {}),
        timeoutMs: Math.min(3600000, Math.ceil(remaining)),
      },
      signal,
    );

    if (result.failure) {
      throw new SourceError('BROWSER_FAILED', 'The page script did not produce a usable result', { reason: result.failure });
    }

    return (result.value ?? null) as T;
  }

  /** Since level 1.5, only in the browser of a site check: whether its browser passed the [check] the page shows. */
  async pass(check: SiteCheck, signal?: AbortSignal): Promise<boolean> {
    const known: SiteCheckName = check;
    const remaining = this.deadline - this.now();

    if (remaining < 1) {
      throw new SourceError('CHALLENGE_SOLVER_TIMEOUT', 'No time is left for the check of the site');
    }

    const request = { action: 'pass' as const, check: known, timeoutMs: Math.min(3600000, Math.ceil(remaining)) };

    return (await this.relay.call(this.browser, request, signal)).passed === true;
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
