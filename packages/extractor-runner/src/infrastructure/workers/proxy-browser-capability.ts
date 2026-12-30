import type { BrowserCapability, BrowserRequest, BrowserTask, JsonObject, JsonValue } from '@manga-happiness/extractor-sdk';
import { ProxyBrowserPage } from './proxy-browser-page.js';
import type { RpcPort } from './rpc-port.js';
import type { WorkerCallbacks } from './worker-callbacks.js';

/**
 * Browser verification and automatic tasks from a worker: the main thread owns interventions, the
 * solver queue and the browser, and calls back into the worker to run the source's own `collect`,
 * `validate` and task function.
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

  /** The main thread admits the task only for a source that declares `browserAutomation`. */
  async run<T extends JsonValue>(task: BrowserTask<T>): Promise<T> {
    const run = this.callbacks.register(async (args, signal) => {
      const page = new ProxyBrowserPage(this.rpc, this.callbacks, args[0] as number);

      try {
        return await task.run(page, signal);
      } finally {
        page.close();
      }
    });

    try {
      return await this.rpc.call<T>(
        'browser.run',
        {
          binding: this.binding,
          task: {
            url: task.url,
            origin: task.origin,
            reason: task.reason,
            timeoutMs: task.timeoutMs,
            ...(task.operationId ? { operationId: task.operationId } : {}),
          },
          run,
        },
        task.signal,
      );
    } finally {
      this.callbacks.release(run);
    }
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
    const { automatic } = request;
    const collectAutomatic = automatic
      ? this.callbacks.register((args, signal) =>
          automatic.collect(new ProxyBrowserPage(this.rpc, this.callbacks, args[0] as number), signal),
        )
      : undefined;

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
          ...(automatic && collectAutomatic !== undefined
            ? { automatic: { checks: [...automatic.checks], collect: collectAutomatic } }
            : {}),
        },
        request.signal,
      );
    } finally {
      this.callbacks.release(collect);
      this.callbacks.release(validate);

      if (collectAutomatic !== undefined) {
        this.callbacks.release(collectAutomatic);
      }
    }
  }
}
