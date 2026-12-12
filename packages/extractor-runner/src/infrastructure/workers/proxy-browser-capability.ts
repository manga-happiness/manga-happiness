import type { BrowserCapability, BrowserRequest, JsonObject, JsonValue } from '@manga-happiness/extractor-sdk';
import { ProxyBrowserPage } from './proxy-browser-page.js';
import type { RpcPort } from './rpc-port.js';
import type { WorkerCallbacks } from './worker-callbacks.js';

/**
 * Browser verification from a worker: the main thread owns interventions and the browser, and
 * calls back into the worker to run the source's own `collect` and `validate`.
 */
export class ProxyBrowserCapability implements BrowserCapability {
  constructor(
    private readonly rpc: RpcPort,
    private readonly callbacks: WorkerCallbacks,
    private readonly binding: string,
  ) {}

  /** No retained result is `undefined` for the source, as in the SDK contract; the channel carries it as `null`. */
  async getResult<T extends JsonValue>(operationId: string, reference: JsonObject): Promise<T | undefined> {
    const retained = await this.rpc.call<T | null>('browser.result', { binding: this.binding, operationId, reference });

    return retained ?? undefined;
  }

  async resolve<T extends JsonValue>(request: BrowserRequest<T>): Promise<T> {
    const collect = this.callbacks.register(async (args, signal) => {
      const page = new ProxyBrowserPage(this.rpc, this.callbacks, args[0] as number);

      try {
        return await request.collect(page, signal);
      } finally {
        page.close();
      }
    });
    const validate = this.callbacks.register((args) => request.validate(args[0] as T));

    try {
      return await this.rpc.call<T>(
        'browser.resolve',
        {
          binding: this.binding,
          request: {
            url: request.url,
            origin: request.origin,
            reason: request.reason,
            reference: request.reference,
            timeoutMs: request.timeoutMs,
            ...(request.operationId ? { operationId: request.operationId } : {}),
          },
          collect,
          validate,
        },
        request.signal,
      );
    } finally {
      this.callbacks.release(collect);
      this.callbacks.release(validate);
    }
  }
}
