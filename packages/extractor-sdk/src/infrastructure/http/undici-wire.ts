import { ProxyAgent } from 'undici';
import type { HttpWire } from '../../application/ports/http-wire.js';
import type { HttpWireRequest } from '../../application/models/http-wire-request.js';

/** Node's own `fetch`, with one undici proxy agent per effective proxy. */
export class UndiciWire implements HttpWire {
  private proxies = new Map<string, ProxyAgent>();

  async send(request: HttpWireRequest): Promise<Response> {
    const init: RequestInit & { dispatcher?: ProxyAgent } = {
      method: request.method,
      headers: request.headers,
      signal: request.signal,
      redirect: 'manual',
    };

    if (request.body !== undefined) {
      init.body = request.body as BodyInit;
    }

    if (request.proxy) {
      let dispatcher = this.proxies.get(request.proxy);

      if (!dispatcher) {
        dispatcher = new ProxyAgent(request.proxy);
        this.proxies.set(request.proxy, dispatcher);
      }

      init.dispatcher = dispatcher;
    }

    return await globalThis.fetch(request.url, init);
  }

  async close(): Promise<void> {
    const proxies = [...this.proxies.values()];

    this.proxies.clear();
    await Promise.all(proxies.map((proxy) => proxy.close()));
  }
}
