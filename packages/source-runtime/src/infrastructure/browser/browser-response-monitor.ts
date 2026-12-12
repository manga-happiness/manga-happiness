import { SourceError } from '@manga-happiness/extractor-sdk';
import type { BrowserResponseFilter, BrowserResponseObservation, JsonValue } from '@manga-happiness/extractor-sdk';
import type { CDPSession, Page } from 'playwright';

const BODY_LIMIT = 256 * 1024;

interface Subscription {
  prefix: URL;
  bytes: number;
  maximum: number;
  count: number;
  listener: (response: BrowserResponseObservation) => void;
}

interface Request {
  url: string;
  method: string;
  json?: JsonValue;
  response?: { url: string; status: number; mimeType: string; headers: Record<string, string> };
}

/** Chromium bounds its capture buffer before JSON crosses into the Node process. */
export class BrowserResponseMonitor {
  private session?: CDPSession;
  private subscriptions = new Set<Subscription>();
  private requests = new Map<string, Request>();
  private closed = false;

  constructor(private page: Page) {}

  async initialize(): Promise<void> {
    this.session = await this.page.context().newCDPSession(this.page);
    await this.session.send('Network.enable', {
      maxResourceBufferSize: BODY_LIMIT,
      maxTotalBufferSize: BODY_LIMIT * 8,
      maxPostDataSize: BODY_LIMIT,
    });
    this.session.on('Network.requestWillBeSent', ({ requestId, request }) => {
      if (!this.matchesAny(request.url) || this.requests.size >= 256) {
        return;
      }

      const record: Request = { url: request.url, method: request.method };

      if (request.postData && Buffer.byteLength(request.postData) <= BODY_LIMIT) {
        try {
          record.json = JSON.parse(request.postData) as JsonValue;
        } catch {
          /* Not JSON. */
        }
      }

      this.requests.set(requestId, record);
    });
    this.session.on('Network.responseReceived', ({ requestId, response }) => {
      const request = this.requests.get(requestId);

      if (request) {
        request.response = response;
      }
    });
    this.session.on('Network.loadingFinished', ({ requestId }) => {
      const request = this.requests.get(requestId);

      this.requests.delete(requestId);

      if (request?.response) {
        void this.deliver(requestId, request);
      }
    });
    this.session.on('Network.loadingFailed', ({ requestId }) => this.requests.delete(requestId));
    this.page.once('close', () => {
      void this.close();
    });
  }

  private matches(subscription: Subscription, candidate: string): boolean {
    try {
      const url = new URL(candidate);

      return url.origin === subscription.prefix.origin && url.pathname.startsWith(subscription.prefix.pathname);
    } catch {
      return false;
    }
  }

  private matchesAny(url: string): boolean {
    return [...this.subscriptions].some((subscription) => this.matches(subscription, url));
  }

  observe(filter: BrowserResponseFilter, listener: Subscription['listener']): () => void {
    const prefix = new URL(filter.urlPrefix);
    const bytes = filter.maxBodyBytes ?? 64 * 1024;
    const maximum = filter.maxResponses ?? 64;

    if (
      this.closed ||
      !['http:', 'https:'].includes(prefix.protocol) ||
      prefix.username ||
      prefix.password ||
      !Number.isSafeInteger(bytes) ||
      bytes < 1 ||
      bytes > BODY_LIMIT ||
      !Number.isSafeInteger(maximum) ||
      maximum < 1 ||
      maximum > 256 ||
      this.subscriptions.size >= 8
    ) {
      throw new SourceError('INVALID_ARGUMENT', 'Invalid or closed browser response observation');
    }

    const subscription = { prefix, bytes, maximum, count: 0, listener };

    this.subscriptions.add(subscription);

    return () => {
      this.subscriptions.delete(subscription);

      if (!this.subscriptions.size) {
        this.requests.clear();
      }
    };
  }

  private async deliver(requestId: string, request: Request): Promise<void> {
    const response = request.response!;

    for (const subscription of [...this.subscriptions]) {
      if (!this.matches(subscription, request.url) || !this.matches(subscription, response.url)) {
        continue;
      }

      const observation: BrowserResponseObservation = {
        url: response.url,
        requestUrl: request.url,
        requestMethod: request.method,
        ...(request.json !== undefined ? { requestJson: request.json } : {}),
        status: response.status,
      };

      if (++subscription.count > subscription.maximum) {
        observation.error = 'RESPONSE_LIMIT';
      } else if (!/^(application\/(?:[\w.-]+\+)?json)(?:;|$)/i.test(response.mimeType)) {
        observation.error = 'NOT_JSON';
      } else {
        const length = Object.entries(response.headers).find(([key]) => key.toLowerCase() === 'content-length')?.[1];

        if (length && Number(length) > subscription.bytes) {
          observation.error = 'BODY_TOO_LARGE';
        } else {
          try {
            const body = await this.session!.send('Network.getResponseBody', { requestId });

            if (body.body.length > (body.base64Encoded ? Math.ceil(subscription.bytes / 3) * 4 : subscription.bytes)) {
              observation.error = 'BODY_TOO_LARGE';
            } else {
              const value = body.base64Encoded ? Buffer.from(body.body, 'base64').toString('utf8') : body.body;

              if (Buffer.byteLength(value) > subscription.bytes) {
                observation.error = 'BODY_TOO_LARGE';
              } else {
                try {
                  observation.json = JSON.parse(value) as JsonValue;
                } catch {
                  observation.error = 'INVALID_JSON';
                }
              }
            }
          } catch {
            observation.error = 'UNAVAILABLE';
          }
        }
      }

      if (this.closed || !this.subscriptions.has(subscription)) {
        continue;
      }

      try {
        subscription.listener(observation);
      } catch {
        /* An observer cannot disrupt navigation. */
      }

      if (observation.error === 'RESPONSE_LIMIT') {
        this.subscriptions.delete(subscription);
      }
    }
  }

  async close(): Promise<void> {
    if (this.closed) {
      return;
    }

    this.closed = true;
    this.subscriptions.clear();
    this.requests.clear();
    await this.session?.detach().catch(() => {});
  }
}
