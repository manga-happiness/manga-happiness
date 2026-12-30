import { createServer } from 'node:http';
import type { Server } from 'node:http';
import type { AddressInfo } from 'node:net';

export const TRAWL_USER_AGENT = 'Mozilla/5.0 (X11; Linux x86_64; rv:159.0) Gecko/20100101 Firefox/159.0';

/**
 * Browser sessions as trawl 2.0.1 offers them, for the fixture whose reader asks for a check of the site. It runs no
 * page: [state] is what the reader shows, [passes] whether the check does and [pages] what the reader then holds.
 */
export class FakeTrawl {
  readonly calls: { call: string; body: Record<string, unknown> }[] = [];
  readonly sessions = new Set<string>();
  state: { limited?: number } = {};
  passes = true;
  pages = 2;
  /** Holds the check until it settles. */
  hold: Promise<void> | undefined;
  private server!: Server;

  async start(): Promise<this> {
    this.server = createServer((request, response) => {
      const parts: Buffer[] = [];

      request.on('data', (part: Buffer) => parts.push(part));
      request.on('end', () => {
        const body = parts.length ? (JSON.parse(Buffer.concat(parts).toString()) as Record<string, unknown>) : {};

        void this.answer(`${request.method} ${request.url}`, body).then(([status, value]) => {
          response.writeHead(status, { 'content-type': 'application/json' });
          response.end(JSON.stringify(value));
        });
      });
    });
    await new Promise<void>((resolve) => this.server.listen(0, '127.0.0.1', resolve));

    return this;
  }

  get endpoint(): string {
    return `http://127.0.0.1:${(this.server.address() as AddressInfo).port}`;
  }

  names(): string[] {
    return this.calls.map(({ call }) => call.replace(/\/sessions\/[^/]+/, '/sessions/:id'));
  }

  async close(): Promise<void> {
    this.server.closeAllConnections();
    await new Promise((resolve) => this.server.close(resolve));
  }

  private async answer(call: string, body: Record<string, unknown>): Promise<[number, unknown]> {
    this.calls.push({ call, body });

    if (call === 'POST /sessions') {
      this.sessions.add(String(body.id));

      return [201, { id: body.id, busy: false, keepPage: true }];
    }

    const [, id = '', action = ''] = /^\w+ \/sessions\/([^/]+)\/?(.*)$/.exec(call) ?? [];

    if (!this.sessions.has(id)) {
      return [404, { error: 'Session not found; create a new session' }];
    }

    if (call.startsWith('DELETE')) {
      this.sessions.delete(id);

      return [200, { status: 'ok' }];
    }

    switch (action) {
      case 'eval': {
        const script = String(body.expression);

        if (script === 'navigator.userAgent') {
          return [200, { value: TRAWL_USER_AGENT }];
        }

        return [
          200,
          { value: { text: JSON.stringify(script.includes('reader-state') ? this.state : { by: 'solver', pages: this.pages }) } },
        ];
      }
      case 'solveCaptchas':
        await this.hold;

        return [200, { attempted: ['turnstile'], solved: this.passes ? ['turnstile'] : [] }];
      case 'cookies':
        return [
          200,
          {
            cookies: [
              {
                name: 'reader',
                value: 'PRIVATE-COOKIE',
                domain: '127.0.0.1',
                path: '/',
                expires: -1,
                httpOnly: true,
                secure: false,
                sameSite: 'Lax',
              },
            ],
          },
        ];
      default:
        return [200, { url: body.url, html: '<html>PRIVATE-PAGE</html>' }];
    }
  }
}
