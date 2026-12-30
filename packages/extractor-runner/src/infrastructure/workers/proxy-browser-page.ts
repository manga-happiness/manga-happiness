import type {
  BrowserObservation,
  BrowserPage,
  BrowserResponseFilter,
  BrowserResponseObservation,
  JsonValue,
  SiteCheck,
} from '@manga-happiness/extractor-sdk';
import type { RpcPort } from './rpc-port.js';
import type { WorkerCallbacks } from './worker-callbacks.js';

/**
 * The page a source collector drives from a worker. Every call goes to the main thread, which
 * relays it to the browser of the solver; observations come back as callbacks.
 */
export class ProxyBrowserPage implements BrowserPage {
  private observers = new Set<number>();

  constructor(
    private readonly rpc: RpcPort,
    private readonly callbacks: WorkerCallbacks,
    private readonly page: number,
  ) {}

  async goto(url: string, signal?: AbortSignal): Promise<void> {
    await this.rpc.call('page.call', { page: this.page, call: { action: 'goto', url } }, signal);
  }

  async imageUrls(): Promise<string[]> {
    const result = await this.rpc.call<{ urls?: string[] }>('page.call', { page: this.page, call: { action: 'imageUrls' } });

    return result.urls ?? [];
  }

  async evaluate<T extends JsonValue>(script: string, argument?: JsonValue, signal?: AbortSignal): Promise<T> {
    const result = await this.rpc.call<{ value: JsonValue }>(
      'page.call',
      { page: this.page, call: { action: 'evaluate', script, ...(argument !== undefined ? { argument } : {}) } },
      signal,
    );

    return result.value as T;
  }

  /** Only the browser of a site check can. */
  async pass(check: SiteCheck, signal?: AbortSignal): Promise<boolean> {
    const result = await this.rpc.call<{ passed: boolean }>('page.call', { page: this.page, call: { action: 'pass', check } }, signal);

    return result.passed;
  }

  observeResources(listener: (resource: BrowserObservation) => boolean | void): () => void {
    return this.observe(
      (args) => listener(args[0] as BrowserObservation) === true,
      (observer) => ({ action: 'observeResources', observer: String(observer) }),
    );
  }

  observeResponses(filter: BrowserResponseFilter, listener: (response: BrowserResponseObservation) => void): () => void {
    return this.observe(
      (args) => {
        listener(args[0] as BrowserResponseObservation);

        return false;
      },
      (observer) => ({ action: 'observeResponses', observer: String(observer), filter: { ...filter } }),
    );
  }

  /** Stops every observation this page registered. */
  close(): void {
    for (const observer of this.observers) {
      this.callbacks.release(observer);
    }

    this.observers.clear();
  }

  private observe(listener: (args: unknown[]) => boolean, call: (observer: number) => Record<string, unknown>): () => void {
    const observer = this.callbacks.register((args) => listener(args));

    this.observers.add(observer);
    void this.rpc.call('page.call', { page: this.page, call: call(observer) }).catch(() => {});

    return () => {
      if (this.observers.delete(observer)) {
        this.callbacks.release(observer);
        void this.rpc.call('page.call', { page: this.page, call: { action: 'unobserve', observer: String(observer) } }).catch(() => {});
      }
    };
  }
}
