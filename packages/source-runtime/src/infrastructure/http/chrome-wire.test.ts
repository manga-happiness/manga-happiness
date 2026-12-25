import { createHash } from 'node:crypto';
import { lookup } from 'node:dns/promises';
import { createServer } from 'node:http';
import type { IncomingMessage, Server, ServerResponse } from 'node:http';
import { connect, createServer as createTcpServer } from 'node:net';
import type { AddressInfo, Socket } from 'node:net';
import { brotliCompressSync, gzipSync, zstdCompressSync } from 'node:zlib';
import { DefaultHttpTransport, MemorySession } from '@manga-happiness/extractor-sdk';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { requestLanguage } from '../../domain/services/browser-languages.js';
import { ChromeWire } from './chrome-wire.js';
import { IMPIT_PROFILE_HEADERS } from './impit-profiles.js';
import type { ImpitModule } from './impit-module.js';
import { loadImpit } from './impit-loader.js';

const LINUX_CHROME = 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/152.0.0.0 Safari/537.36';
const WINDOWS_CHROME = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/157.0.0.0 Safari/537.36';
const MAC_CHROME = 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36';
const FIREFOX = 'Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0';
const CUSTOM = 'ExampleReader/2.1';

/**
 * JA4 of the ClientHello the real browsers sent to a local TLS listener, measured with the spike of this change:
 * Google Chrome 158.0.8127.108 installed on Windows, and the Chromium 159.0.8154.6 that Playwright 1.65.1 pins.
 */
const MEASURED_JA4 = {
  chrome158: 't13d1517h2_8daaf6152771_cb7bf5808d99',
  chromium159: 't13d1516h2_8daaf6152771_806a8c22fdea',
};

let impit: ImpitModule;
let server: Server;
let base: string;
let seen: { path: string; headers: string[]; raw: string[]; body: string }[] = [];
let streamed = { written: 0, closed: false };

beforeAll(async () => {
  impit = await loadImpit();
  server = createServer((request, response) => void route(request, response));
  await listen(server);
  base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
});

afterAll(async () => {
  // impit keeps its connections alive; only the test ends them.
  server.closeAllConnections();
  await new Promise((resolve) => server.close(resolve));
});

async function route(request: IncomingMessage, response: ServerResponse): Promise<void> {
  const chunks: Buffer[] = [];

  for await (const chunk of request) {
    chunks.push(chunk as Buffer);
  }

  const path = request.url ?? '/';
  const raw = request.rawHeaders;

  seen.push({
    path,
    raw,
    headers: raw.filter((_, index) => index % 2 === 0).map((name) => name.toLowerCase()),
    body: Buffer.concat(chunks).toString(),
  });

  if (path === '/redirect') {
    response.writeHead(302, { location: '/landing', 'set-cookie': 'step=one; Path=/' });
    response.end('moved');
  } else if (path === '/cookies') {
    response.setHeader('set-cookie', ['first=1; Path=/', 'second=2; Path=/']);
    response.end('ok');
  } else if (path === '/json') {
    response.writeHead(200, { 'content-type': 'application/json' });
    response.end(JSON.stringify({ method: request.method, type: request.headers['content-type'], body: Buffer.concat(chunks).toString() }));
  } else if (path.startsWith('/encoded/')) {
    const encoding = path.slice('/encoded/'.length);
    const text = 'hello from an encoded body';
    const body = encoding === 'gzip' ? gzipSync(text) : encoding === 'br' ? brotliCompressSync(text) : zstdCompressSync(text);

    response.writeHead(200, { 'content-encoding': encoding, 'content-length': String(body.length) });
    response.end(body);
  } else if (path === '/stream') {
    streamed = { written: 0, closed: false };
    response.on('close', () => {
      streamed.closed = true;
    });
    response.writeHead(200, { 'content-type': 'application/octet-stream' });
    const chunk = Buffer.alloc(64 * 1024, 1);

    while (!streamed.closed && streamed.written < 64 * 1024 * 1024) {
      streamed.written += chunk.length;

      if (!response.write(chunk)) {
        await new Promise((resolve) => {
          response.once('drain', resolve);
          response.once('close', resolve);
        });
      }
    }

    response.end();
  } else if (path === '/slow') {
    await new Promise((resolve) => setTimeout(resolve, 5000));
    response.end('late');
  } else {
    response.end('ok');
  }
}

function listen(target: Server | ReturnType<typeof createTcpServer>, host = '127.0.0.1'): Promise<void> {
  return new Promise((resolve) => target.listen(0, host, () => resolve()));
}

function transport(userAgent: string, session = new MemorySession({ userAgent, policy: 'fixed' })): DefaultHttpTransport {
  return new DefaultHttpTransport({ session, wire: new ChromeWire(impit), requestsPerSecond: 10000 });
}

function last(): (typeof seen)[number] {
  return seen.at(-1)!;
}

function header(entry: (typeof seen)[number], name: string): string | undefined {
  const index = entry.raw.findIndex((value, position) => position % 2 === 0 && value.toLowerCase() === name);

  return index === -1 ? undefined : entry.raw[index + 1];
}

describe('Chrome-like source HTTP client', () => {
  it("asks for the source's language, whatever each request sets, as its browser does", async () => {
    const asked = async (language: string, headers: Record<string, string>) => {
      const session = new MemorySession({ userAgent: LINUX_CHROME, policy: 'fixed' });
      const wire = new ChromeWire(impit, () => undefined, requestLanguage(language));
      const http = new DefaultHttpTransport({ session, wire, requestsPerSecond: 10000 });

      seen = [];
      await (await http.request({ url: `${base}/language`, headers })).body?.cancel();
      const { raw } = seen[0]!;

      return raw.filter((_, index) => index % 2 === 1 && raw[index - 1]!.toLowerCase() === 'accept-language');
    };

    expect(await asked('pt-BR', {})).toEqual(['pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7']);
    expect(await asked('pt-BR', { 'Accept-Language': 'pt-BR' })).toEqual(['pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7']);
    // A source of no single language chooses its own; the rest is filled with English.
    expect(await asked('all', { 'Accept-Language': 'ja' })).toEqual(['ja']);
    expect(await asked('all', {})).toEqual(['en-US,en;q=0.9']);
  });

  it('returns redirects as they are, with every Set-Cookie, and lets the transport follow them', async () => {
    const wire = new ChromeWire(impit);
    const signal = new AbortController().signal;
    const headers = new Headers({ 'user-agent': LINUX_CHROME });
    const redirect = await wire.send({ url: new URL(`${base}/redirect`), method: 'GET', headers, signal });

    expect(redirect.status).toBe(302);
    expect(redirect.headers.get('location')).toBe('/landing');
    expect(redirect.headers.getSetCookie()).toEqual(['step=one; Path=/']);
    expect(redirect.url).toBe(`${base}/redirect`);
    await redirect.body?.cancel();

    const cookies = await wire.send({ url: new URL(`${base}/cookies`), method: 'GET', headers, signal });

    expect(cookies.headers.getSetCookie()).toEqual(['first=1; Path=/', 'second=2; Path=/']);
    await cookies.text();
    seen = [];
    await (await wire.send({ url: new URL(`${base}/after`), method: 'GET', headers, signal })).text();
    // impit keeps no cookies of its own: only the session's CookieJar sends them.
    expect(header(last(), 'cookie')).toBeUndefined();

    const http = transport(LINUX_CHROME);

    try {
      seen = [];
      const landed = await http.request({ url: `${base}/redirect` });

      expect(await landed.text()).toBe('ok');
      expect(landed.url).toBe(`${base}/landing`);
      expect(seen.map((entry) => entry.path)).toEqual(['/redirect', '/landing']);
      expect(header(last(), 'cookie')).toBe('step=one');
      expect(header(last(), 'user-agent')).toBe(LINUX_CHROME);
    } finally {
      await http.close();
    }
  });

  it('sends a JSON body with the source content type', async () => {
    const http = transport(LINUX_CHROME);

    try {
      const response = await http.request({
        url: `${base}/json`,
        method: 'post',
        headers: { 'content-type': 'application/json; charset=utf-8', accept: 'application/json' },
        body: JSON.stringify({ search: 'a', page: 1 }),
      });

      expect(await response.json()).toEqual({
        method: 'POST',
        type: 'application/json; charset=utf-8',
        body: '{"search":"a","page":1}',
      });
    } finally {
      await http.close();
    }
  });

  it.each(['gzip', 'br', 'zstd'])('decodes a %s body and drops the headers of the encoded one', async (encoding) => {
    const http = transport(LINUX_CHROME);

    try {
      const response = await http.request({ url: `${base}/encoded/${encoding}` });

      expect(header(last(), 'accept-encoding')).toBe('gzip, deflate, br, zstd');
      expect(response.headers.get('content-encoding')).toBeNull();
      expect(response.headers.get('content-length')).toBeNull();
      expect(await response.text()).toBe('hello from an encoded body');
    } finally {
      await http.close();
    }
  });

  it('keeps backpressure on a body and stops the transfer when it is cancelled midway', async () => {
    const http = transport(LINUX_CHROME);

    try {
      const response = await http.request({ url: `${base}/stream` });
      const reader = response.body!.getReader();

      await reader.read();
      await new Promise((resolve) => setTimeout(resolve, 300));
      // Only socket and client buffers run ahead of a reader that stopped.
      expect(streamed.written).toBeLessThan(16 * 1024 * 1024);
      await reader.cancel();
      await expect.poll(() => streamed.closed, { timeout: 5000 }).toBe(true);
    } finally {
      await http.close();
    }
  });

  it('leaves by the IP family the session prefers, and by another one when the site has no address of it', async () => {
    const addresses: string[] = [];
    const dual = createServer((request, response) => {
      addresses.push(request.socket.remoteAddress ?? '');
      response.end('ok');
    });
    let family: 4 | 6 | undefined;
    const wire = new ChromeWire(impit, () => family);
    const send = async (host: string) => {
      const response = await wire.send({
        url: new URL(`http://${host}:${(dual.address() as AddressInfo).port}/`),
        method: 'GET',
        headers: new Headers({ 'user-agent': LINUX_CHROME }),
        signal: new AbortController().signal,
      });

      await response.text();

      return addresses.at(-1);
    };

    await listen(dual, '::');

    try {
      const families = (await lookup('localhost', { all: true })).map((entry) => entry.family);

      family = 4;
      expect(await send('localhost')).toBe(families.includes(4) ? '::ffff:127.0.0.1' : '::1');
      expect(await send('[::1]')).toBe('::1');
      family = 6;
      expect(await send('localhost')).toBe(families.includes(6) ? '::1' : '::ffff:127.0.0.1');
      expect(await send('127.0.0.1')).toBe('::ffff:127.0.0.1');
    } finally {
      dual.closeAllConnections();
      await new Promise((resolve) => dual.close(resolve));
    }
  });

  it('rejects with the abort reason when the request is aborted before the response', async () => {
    const wire = new ChromeWire(impit);
    const controller = new AbortController();
    const sending = wire.send({
      url: new URL(`${base}/slow`),
      method: 'GET',
      headers: new Headers({ 'user-agent': LINUX_CHROME }),
      signal: controller.signal,
    });

    setTimeout(() => controller.abort(), 100);
    await expect(sending).rejects.toMatchObject({ name: 'AbortError' });
  });

  it.each([
    [LINUX_CHROME, '"Linux"', '"Chromium";v="152", "Not?A_Brand";v="24", "Google Chrome";v="152"'],
    [WINDOWS_CHROME, '"Windows"', '"Not-A.Brand";v="99", "Google Chrome";v="157", "Chromium";v="157"'],
    [MAC_CHROME, '"macOS"', '"Google Chrome";v="159", "Not/A)Brand";v="8", "Chromium";v="159"'],
  ])('derives the client hints of %s, replacing those of the source', async (userAgent, platform, brands) => {
    const http = transport(userAgent);

    try {
      await (
        await http.request({
          url: `${base}/hints`,
          headers: { 'sec-ch-ua-platform': '"Android"', 'sec-ch-ua': '"Other";v="1"', accept: '*/*' },
        })
      ).text();

      expect(header(last(), 'sec-ch-ua')).toBe(brands);
      expect(header(last(), 'sec-ch-ua-mobile')).toBe('?0');
      expect(header(last(), 'sec-ch-ua-platform')).toBe(platform);
      expect(last().headers.filter((name) => name === 'sec-ch-ua-platform')).toHaveLength(1);
    } finally {
      await http.close();
    }
  });

  it.each([FIREFOX, CUSTOM])('sends no client hints for %s', async (userAgent) => {
    const http = transport(userAgent);

    try {
      await (await http.request({ url: `${base}/hints`, headers: { accept: 'text/html' } })).text();

      expect(last().headers.filter((name) => name.startsWith('sec-ch-ua'))).toEqual([]);
      expect(header(last(), 'user-agent')).toBe(userAgent);
      expect(header(last(), 'accept')).toBe('text/html');
    } finally {
      await http.close();
    }
  });

  it.each([LINUX_CHROME, WINDOWS_CHROME, FIREFOX, CUSTOM, 'Mozilla/5.0 Chrome/90.0.0.0', 'Mozilla/5.0 Chrome/999.0.0.0'])(
    'adds no header of its own for %s beyond the defaults of Fetch',
    async (userAgent) => {
      const wire = new ChromeWire(impit);

      await (
        await wire.send({
          url: new URL(`${base}/plain`),
          method: 'GET',
          headers: new Headers({ 'user-agent': userAgent, referer: `${base}/` }),
          signal: new AbortController().signal,
        })
      ).text();

      const hints = userAgent.includes('Chrome/') ? ['sec-ch-ua', 'sec-ch-ua-mobile', 'sec-ch-ua-platform'] : [];

      // A header outside this list means impit started adding one that the wire must blank as well.
      expect(new Set(last().headers)).toEqual(new Set(['host', 'user-agent', 'referer', 'accept', 'accept-encoding', ...hints]));
      expect(header(last(), 'accept')).toBe('*/*');
      expect(IMPIT_PROFILE_HEADERS).toContain('te');
    },
  );
});

describe('Chrome-like TLS handshake', () => {
  it.each([
    ['Chrome 158 for a Chrome 159 User-Agent', MAC_CHROME, MEASURED_JA4.chrome158],
    ['Chrome 158 for a Chrome 157 User-Agent', WINDOWS_CHROME, MEASURED_JA4.chrome158],
    ['Chromium 159 for a Chrome 152 User-Agent', LINUX_CHROME, MEASURED_JA4.chromium159],
  ])('presents the ClientHello of %s', async (_name, userAgent, expected) => {
    const capture = await helloCapture();

    try {
      await sendTo(`https://localhost:${capture.port}/`, userAgent);
      expect(ja4(await capture.hello)).toBe(expected);
    } finally {
      capture.close();
    }
  });

  it('presents the same ClientHello through an HTTP proxy tunnel', async () => {
    const capture = await helloCapture();
    const tunnels: string[] = [];
    const proxy = createServer();

    proxy.on('connect', (request: IncomingMessage, client: Socket) => {
      tunnels.push(request.url ?? '');
      const upstream = connect(capture.port, '127.0.0.1', () => {
        client.write('HTTP/1.1 200 Connection Established\r\n\r\n');
        upstream.pipe(client);
        client.pipe(upstream);
      });

      upstream.on('error', () => client.destroy());
      client.on('error', () => upstream.destroy());
    });
    await listen(proxy);

    try {
      const proxyUrl = `http://127.0.0.1:${(proxy.address() as AddressInfo).port}`;

      await sendTo(`https://localhost:${capture.port}/`, MAC_CHROME, proxyUrl);
      expect(tunnels).toEqual([`localhost:${capture.port}`]);
      expect(ja4(await capture.hello)).toBe(MEASURED_JA4.chrome158);
    } finally {
      capture.close();
      proxy.closeAllConnections();
      await new Promise((resolve) => proxy.close(resolve));
    }
  });
});

/** Sends one request that cannot complete: the listener reads the ClientHello and closes the connection. */
async function sendTo(url: string, userAgent: string, proxy?: string): Promise<void> {
  const wire = new ChromeWire(impit);
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 5000);

  try {
    await wire
      .send({
        url: new URL(url),
        method: 'GET',
        headers: new Headers({ 'user-agent': userAgent }),
        signal: controller.signal,
        ...(proxy ? { proxy } : {}),
      })
      .then((response) => response.body?.cancel())
      .catch(() => {});
  } finally {
    clearTimeout(timer);
    await wire.close();
  }
}

/** A TCP listener that keeps the first TLS ClientHello it receives; it never answers the handshake. */
async function helloCapture(): Promise<{ port: number; hello: Promise<Buffer>; close: () => void }> {
  let resolveHello!: (hello: Buffer) => void;
  const hello = new Promise<Buffer>((resolve) => {
    resolveHello = resolve;
  });
  const sockets = new Set<Socket>();
  const listener = createTcpServer((socket) => {
    sockets.add(socket);
    let received = Buffer.alloc(0);

    socket.on('data', (chunk: Buffer) => {
      received = Buffer.concat([received, chunk]);
      const message = clientHello(received);

      if (message) {
        resolveHello(message);
        socket.destroy();
      }
    });
    socket.on('error', () => {});
  });

  await listen(listener, '::');

  return {
    port: (listener.address() as AddressInfo).port,
    hello,
    close: () => {
      sockets.forEach((socket) => socket.destroy());
      listener.close();
    },
  };
}

/** The ClientHello body once its TLS records are complete, without the handshake header. */
function clientHello(buffer: Buffer): Buffer | undefined {
  const parts: Buffer[] = [];

  for (let offset = 0; offset + 5 <= buffer.length;) {
    const length = buffer.readUInt16BE(offset + 3);

    if (buffer[offset] !== 22 || offset + 5 + length > buffer.length) {
      return undefined;
    }

    parts.push(buffer.subarray(offset + 5, offset + 5 + length));
    offset += 5 + length;
    const handshake = Buffer.concat(parts);

    if (handshake.length >= 4 && handshake.length >= 4 + handshake.readUIntBE(1, 3)) {
      return handshake.subarray(4, 4 + handshake.readUIntBE(1, 3));
    }
  }

  return undefined;
}

/** JA4 (https://github.com/FoxIO-LLC/ja4) of a ClientHello body, ignoring GREASE values. */
function ja4(hello: Buffer): string {
  const grease = (value: number) => (value & 0x0f0f) === 0x0a0a && value >> 8 === (value & 0xff);
  const hex = (value: number) => value.toString(16).padStart(4, '0');
  const list = (data: Buffer, lengthBytes: number) => {
    const values: number[] = [];
    const length = lengthBytes === 1 ? data[0]! : data.readUInt16BE(0);

    for (let index = lengthBytes; index < lengthBytes + length; index += 2) {
      values.push(data.readUInt16BE(index));
    }

    return values;
  };
  let position = 2 + 32;

  position += 1 + hello[position]!;
  const cipherLength = hello.readUInt16BE(position);

  position += 2;
  const ciphers: number[] = [];

  for (let index = 0; index < cipherLength; index += 2) {
    ciphers.push(hello.readUInt16BE(position + index));
  }

  position += cipherLength;
  position += 1 + hello[position]!;
  const end = position + 2 + hello.readUInt16BE(position);
  const extensions: { type: number; data: Buffer }[] = [];

  for (position += 2; position + 4 <= end;) {
    const length = hello.readUInt16BE(position + 2);

    extensions.push({ type: hello.readUInt16BE(position), data: hello.subarray(position + 4, position + 4 + length) });
    position += 4 + length;
  }

  const extension = (type: number) => extensions.find((candidate) => candidate.type === type)?.data;
  const alpnData = extension(16);
  const alpn = alpnData ? alpnData.subarray(3, 3 + alpnData[2]!).toString() : '';
  const versions = extension(43) ? list(extension(43)!, 1).filter((value) => !grease(value)) : [];
  const signatures = extension(13) ? list(extension(13)!, 2).filter((value) => !grease(value)) : [];
  const suites = ciphers.filter((value) => !grease(value));
  const types = extensions.map((candidate) => candidate.type).filter((value) => !grease(value));
  const sorted = (values: number[]) =>
    [...values]
      .sort((left, right) => left - right)
      .map(hex)
      .join(',');
  const hash = (text: string) => createHash('sha256').update(text).digest('hex').slice(0, 12);
  const prefix = `t${versions.includes(0x0304) ? '13' : '12'}${types.includes(0) ? 'd' : 'i'}${String(Math.min(suites.length, 99)).padStart(2, '0')}${String(Math.min(types.length, 99)).padStart(2, '0')}${alpn ? alpn[0]! + alpn.at(-1)! : '00'}`;
  const extensionPart =
    sorted(types.filter((type) => type !== 0 && type !== 16)) + (signatures.length ? `_${signatures.map(hex).join(',')}` : '');

  return `${prefix}_${hash(sorted(suites))}_${hash(extensionPart)}`;
}
