import type { Transferable } from 'node:worker_threads';
import { fromThreadError, toThreadError } from '../../domain/services/wire-errors.js';
import type { MessageEndpoint } from './message-endpoint.js';
import { Transfer } from './transfer.js';
import type { ThreadError } from '../../domain/models/runtime/thread-error.js';

type Handler = (args: unknown, signal: AbortSignal) => Promise<unknown> | unknown;

type Frame =
  | { k: 'req'; id: number; m: string; a: unknown }
  | { k: 'res'; id: number; v: unknown }
  | { k: 'err'; id: number; e: ThreadError }
  | { k: 'abort'; id: number }
  | { k: 'note'; m: string; a: unknown };

/**
 * Request/response calls between the runner's main thread and a worker, with cancellation.
 * Errors cross as typed, sanitized values; buffers can be transferred without a copy.
 */
export class RpcPort {
  private next = 1;
  private pending = new Map<number, { resolve: (value: unknown) => void; reject: (error: Error) => void }>();
  private handlers = new Map<string, Handler>();
  private running = new Map<number, AbortController>();
  private closed?: Error;

  constructor(private readonly endpoint: MessageEndpoint) {
    endpoint.on('message', (value) => this.receive(value as Frame));
  }

  handle(method: string, handler: Handler): void {
    this.handlers.set(method, handler);
  }

  call<T>(method: string, args: unknown, signal?: AbortSignal, transfer: readonly Transferable[] = []): Promise<T> {
    if (this.closed) {
      return Promise.reject(this.closed);
    }

    signal?.throwIfAborted();
    const id = this.next++;

    return new Promise<T>((resolve, reject) => {
      const onAbort = () => this.endpoint.postMessage({ k: 'abort', id } satisfies Frame);

      signal?.addEventListener('abort', onAbort, { once: true });
      this.pending.set(id, {
        resolve: (value) => {
          signal?.removeEventListener('abort', onAbort);
          resolve(value as T);
        },
        reject: (error) => {
          signal?.removeEventListener('abort', onAbort);
          reject(error);
        },
      });
      this.endpoint.postMessage({ k: 'req', id, m: method, a: args } satisfies Frame, transfer);
    });
  }

  /** One-way notification; the handler's result is ignored. */
  notify(method: string, args: unknown): void {
    if (!this.closed) {
      this.endpoint.postMessage({ k: 'note', m: method, a: args } satisfies Frame);
    }
  }

  /** Fails every pending call, e.g. when the worker died. */
  close(error: Error): void {
    this.closed = error;

    for (const call of this.pending.values()) {
      call.reject(error);
    }

    this.pending.clear();

    for (const controller of this.running.values()) {
      controller.abort(error);
    }

    this.running.clear();
  }

  private receive(frame: Frame): void {
    switch (frame.k) {
      case 'res':
        this.settle(frame.id, (call) => call.resolve(frame.v));
        break;
      case 'err':
        this.settle(frame.id, (call) => call.reject(fromThreadError(frame.e)));
        break;
      case 'abort':
        this.running.get(frame.id)?.abort(new DOMException('Operation aborted', 'AbortError'));
        break;
      case 'note':
        void Promise.resolve()
          .then(() => this.handlers.get(frame.m)?.(frame.a, new AbortController().signal))
          .catch(() => {});
        break;
      case 'req':
        void this.serve(frame);
        break;
    }
  }

  private settle(id: number, action: (call: { resolve: (value: unknown) => void; reject: (error: Error) => void }) => void): void {
    const call = this.pending.get(id);

    if (call) {
      this.pending.delete(id);
      action(call);
    }
  }

  private async serve(frame: { id: number; m: string; a: unknown }): Promise<void> {
    const handler = this.handlers.get(frame.m);
    const controller = new AbortController();

    this.running.set(frame.id, controller);

    try {
      if (!handler) {
        throw new Error('Unknown thread call');
      }

      const value = await handler(frame.a, controller.signal);

      if (value instanceof Transfer) {
        this.endpoint.postMessage({ k: 'res', id: frame.id, v: value.value } satisfies Frame, value.transfer);
      } else {
        this.endpoint.postMessage({ k: 'res', id: frame.id, v: value } satisfies Frame);
      }
    } catch (error) {
      if (!this.closed) {
        this.endpoint.postMessage({ k: 'err', id: frame.id, e: toThreadError(error) } satisfies Frame);
      }
    } finally {
      this.running.delete(frame.id);
    }
  }
}
