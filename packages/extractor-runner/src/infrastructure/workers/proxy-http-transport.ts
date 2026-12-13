import type { HttpRequest, HttpTransport } from '@manga-happiness/extractor-sdk';
import type { RpcPort } from './rpc-port.js';
import type { ProxiedResponse } from '../../application/models/proxied-response.js';

type Priority = NonNullable<HttpRequest['priority']>;

const NULL_BODY = new Set([101, 103, 204, 205, 304]);
const bodies = new WeakMap<Response, number>();

/**
 * The source's `HttpTransport` inside a worker: every request runs on the main thread, which owns
 * the CookieJar, sessions, request gates and challenge handling. Request bodies are transferred,
 * response bodies are pulled chunk by chunk without copies. The wait class of each request is the
 * one of the operation that makes it; a class the source sets on the request is discarded.
 */
export class ProxyHttpTransport implements HttpTransport {
  constructor(
    private readonly rpc: RpcPort,
    private readonly binding: string,
    /** Class of the operation in progress; requests outside any operation are `background`. */
    private readonly priority: () => Priority | undefined,
    private readonly policy?: { requestsPerSecond: number; hosts?: string[] },
  ) {}

  /** Number of the main-thread body behind a response a proxy transport produced. */
  static bodyOf(response: Response): number | undefined {
    return bodies.get(response);
  }

  limited(policy: { requestsPerSecond: number; hosts?: string[] }): ProxyHttpTransport {
    return new ProxyHttpTransport(this.rpc, this.binding, this.priority, policy);
  }

  async request(request: HttpRequest): Promise<Response> {
    const body =
      typeof request.body === 'string'
        ? new TextEncoder().encode(request.body).buffer
        : request.body
          ? request.body.slice().buffer
          : undefined;
    const reply = await this.rpc.call<ProxiedResponse>(
      'http.request',
      {
        binding: this.binding,
        request: {
          url: request.url,
          ...(request.method ? { method: request.method } : {}),
          ...(request.headers ? { headers: { ...request.headers } } : {}),
          ...(request.timeoutMs !== undefined ? { timeoutMs: request.timeoutMs } : {}),
          ...(request.redirect ? { redirect: request.redirect } : {}),
          ...(request.destination ? { destination: request.destination } : {}),
          ...(request.initiator ? { initiator: request.initiator } : {}),
          ...(body ? { body } : {}),
          priority: this.priority() ?? 'background',
        },
        ...(this.policy ? { policy: this.policy } : {}),
      },
      request.signal,
      body ? [body] : [],
    );

    return this.response(reply);
  }

  private response(reply: ProxiedResponse): Response {
    const id = reply.body;
    const rpc = this.rpc;
    const stream =
      id === null || NULL_BODY.has(reply.status)
        ? null
        : new ReadableStream<Uint8Array>(
            {
              async pull(controller) {
                const chunk = await rpc.call<{ done: boolean; chunk?: ArrayBuffer }>('body.read', { body: id });

                if (chunk.done || !chunk.chunk) {
                  controller.close();
                } else {
                  controller.enqueue(new Uint8Array(chunk.chunk));
                }
              },
              cancel() {
                rpc.notify('body.cancel', { body: id });
              },
            },
            { highWaterMark: 0 },
          );
    const response = new Response(stream, { status: reply.status, statusText: reply.statusText, headers: reply.headers });

    Object.defineProperty(response, 'url', { value: reply.url });

    if (id !== null && stream) {
      bodies.set(response, id);
    }

    return response;
  }
}
