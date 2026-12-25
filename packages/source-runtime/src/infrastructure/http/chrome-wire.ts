import type { HttpWire, HttpWireRequest } from '@manga-happiness/extractor-sdk';
import type { AddressFamily } from '../../domain/models/session/address-family.js';
import type { RequestLanguage } from '../../domain/models/identity/request-language.js';
import type { Browser, HttpMethod, Impit, ImpitResponse } from 'impit';
import { chromeClientHints } from '../../domain/services/user-agents.js';
import type { ImpitModule } from './impit-module.js';
import { IMPIT_PROFILE_HEADERS, impitProfile } from './impit-profiles.js';

const ACCEPT_ENCODING = 'gzip, deflate, br, zstd';
const CLIENT_HINTS = new Set(['sec-ch-ua', 'sec-ch-ua-mobile', 'sec-ch-ua-platform']);
/** Encodings impit always decodes, whatever the request asked for. */
const DECODED_ENCODINGS = new Set(['gzip', 'x-gzip', 'deflate', 'br', 'zstd']);
const NULL_BODY_STATUSES = new Set([101, 103, 204, 205, 304]);

/**
 * Sends source traffic through impit with the TLS and HTTP/2 handshake of the browser the session User-Agent
 * claims. One impit client per profile, proxy and IP family keeps its own connections; none follows redirects, stores
 * cookies or times out by itself, because the transport owns all of that.
 *
 * A direct request prefers the IP family the session needs, which is the one its challenge cookies were issued to. A
 * site without an address of that family is still reached by the one the system chooses.
 */
export class ChromeWire implements HttpWire {
  private clients = new Map<string, Impit>();

  constructor(
    private impit: ImpitModule,
    private addressFamily: () => AddressFamily | undefined = () => undefined,
    private language?: RequestLanguage,
  ) {}

  async send(request: HttpWireRequest): Promise<Response> {
    const userAgent = request.headers.get('user-agent') ?? '';
    const family = request.proxy ? undefined : this.addressFamily();
    let response: ImpitResponse;

    try {
      response = await this.exchange(request, userAgent, family);
    } catch (error) {
      // Without a connection nothing was sent, so the request can leave by the other family.
      if (!family || request.signal.aborted || !(error instanceof Error) || error.name !== 'ConnectError') {
        throw error;
      }

      response = await this.exchange(request, userAgent);
    }

    const headers = new Headers(response.headers);
    const encoding = headers.get('content-encoding')?.trim().toLowerCase();

    // impit hands over the decoded body but keeps the headers of the encoded one.
    if (encoding && DECODED_ENCODINGS.has(encoding)) {
      headers.delete('content-encoding');
      headers.delete('content-length');
    }

    const empty = NULL_BODY_STATUSES.has(response.status) || request.method.toUpperCase() === 'HEAD';

    if (empty) {
      await response.body.cancel().catch(() => {});
    }

    const result = new Response(empty ? null : response.body, {
      status: response.status,
      statusText: response.statusText,
      headers,
    });

    Object.defineProperty(result, 'url', { value: request.url.href });

    return result;
  }

  async close(): Promise<void> {
    this.clients.clear();
  }

  private async exchange(request: HttpWireRequest, userAgent: string, family?: AddressFamily): Promise<ImpitResponse> {
    try {
      return await this.client(impitProfile(userAgent), request.proxy, family).fetch(request.url.href, {
        method: request.method.toUpperCase() as HttpMethod,
        headers: wireHeaders(request.headers, userAgent, this.language),
        ...(request.body !== undefined ? { body: request.body } : {}),
        signal: request.signal,
        redirect: 'manual',
      });
    } catch (error) {
      if (request.signal.aborted) {
        throw request.signal.reason ?? new DOMException('The request was aborted', 'AbortError');
      }

      throw error;
    }
  }

  private client(profile: Browser | undefined, proxy: string | undefined, family: AddressFamily | undefined): Impit {
    const key = `${profile ?? 'none'} ${proxy ?? ''} ${family ?? ''}`;
    let client = this.clients.get(key);

    if (!client) {
      client = new this.impit.Impit({
        ...(profile ? { browser: profile } : {}),
        ...(proxy ? { proxyUrl: proxy } : {}),
        // Binding to the unspecified address of a family leaves only the site's addresses of that family.
        ...(family ? { localAddress: family === 4 ? '0.0.0.0' : '::' } : {}),
        followRedirects: false,
        timeout: null,
      });
      this.clients.set(key, client);
    }

    return client;
  }
}

/**
 * The request headers in their order, client hints derived from the User-Agent, the language of the source's browser
 * and every profile default blanked.
 */
function wireHeaders(source: Headers, userAgent: string, language?: RequestLanguage): [string, string][] {
  const headers: [string, string][] = [...chromeClientHints(userAgent)];

  for (const [name, value] of source) {
    if (!CLIENT_HINTS.has(name) && !(name === 'accept-language' && language?.replaces)) {
      headers.push([name, value]);
    }
  }

  if (language && (language.replaces || !source.has('accept-language'))) {
    headers.push(['accept-language', language.header]);
  }

  // Fetch sends `*/*` when a request names no type, and impit's HTTP stack would add it anyway.
  if (!source.has('accept')) {
    headers.push(['accept', '*/*']);
  }

  if (!source.has('accept-encoding')) {
    headers.push(['accept-encoding', ACCEPT_ENCODING]);
  }

  for (const name of IMPIT_PROFILE_HEADERS) {
    if (!headers.some(([present]) => present === name)) {
      headers.push([name, '']);
    }
  }

  return headers;
}
