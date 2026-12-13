import { describe, expect, it } from 'vitest';
import { DefaultHttpTransport } from '../../index.js';
import type { HttpRequest, HttpWire } from '../../index.js';
import { browserReferrer, fetchSite } from './fetch-metadata.js';

describe('fetch metadata rules', () => {
  it.each([
    ['https://www.example.com/work', 'https://www.example.com/cover.png', 'same-origin'],
    ['https://www.example.com/work', 'https://cdn.example.com/cover.png', 'same-site'],
    ['https://example.co.uk/work', 'https://img.example.co.uk/cover.png', 'same-site'],
    ['https://a.blogspot.com/work', 'https://b.blogspot.com/cover.png', 'cross-site'],
    ['https://www.example.com/work', 'https://cdn.other.com/cover.png', 'cross-site'],
    ['http://www.example.com/work', 'https://cdn.example.com/cover.png', 'cross-site'],
    ['http://127.0.0.1:8080/work', 'http://127.0.0.1:9090/cover.png', 'same-site'],
  ])('compares %s with %s as %s', (initiator, target, site) => {
    expect(fetchSite(new URL(initiator), new URL(target))).toBe(site);
  });

  it('sends the referrer a browser sends under strict-origin-when-cross-origin', () => {
    expect(browserReferrer('https://site.test/work?id=1#top', new URL('https://site.test/api'))).toBe('https://site.test/work?id=1');
    expect(browserReferrer('https://site.test/work?id=1', new URL('https://cdn.site.test/cover.png'))).toBe('https://site.test/');
    expect(browserReferrer('https://site.test/work', new URL('http://site.test/plain'))).toBeUndefined();
    expect(browserReferrer('not a url', new URL('https://site.test/'))).toBe('not a url');
  });
});

describe('fetch metadata through the transport', () => {
  /** Every exchange the transport hands to the network, with a redirect to another site on `/elsewhere`. */
  const sent: { url: string; headers: Headers }[] = [];
  const last = () => Object.fromEntries(sent.at(-1)!.headers);
  const wire: HttpWire = {
    async send(exchange) {
      sent.push({ url: exchange.url.href, headers: new Headers(exchange.headers) });

      return exchange.url.pathname === '/elsewhere'
        ? new Response(null, { status: 302, headers: { location: 'https://cdn.other.test/landed' } })
        : new Response('ok');
    },
    async close() {},
  };

  async function send(request: HttpRequest) {
    const http = new DefaultHttpTransport({ requestsPerSecond: 10000, wire });

    await (await http.request(request)).text();
  }

  it('presents a page as a navigation, replacing the source fetch metadata', async () => {
    await send({
      url: 'https://site.test/series/work',
      destination: 'document',
      headers: { 'Sec-Fetch-Mode': 'cors', 'Sec-Fetch-Dest': 'empty', 'Accept-Language': 'pt-BR' },
    });

    expect(last()).toMatchObject({
      'sec-fetch-site': 'none',
      'sec-fetch-mode': 'navigate',
      'sec-fetch-dest': 'document',
      'sec-fetch-user': '?1',
      'upgrade-insecure-requests': '1',
      'accept-language': 'pt-BR',
    });
    expect(last().accept).toMatch(/^text\/html,application\/xhtml\+xml/);
    expect(last().referer).toBeUndefined();

    await send({ url: 'https://site.test/series/work', destination: 'document', headers: { Referer: 'https://site.test/' } });
    expect(last()).toMatchObject({ 'sec-fetch-site': 'same-origin', referer: 'https://site.test/' });
  });

  it('presents an API call as a fetch, keeping the source Accept', async () => {
    await send({
      url: 'https://site.test/api/list',
      destination: 'empty',
      headers: { Accept: 'application/json', 'Upgrade-Insecure-Requests': '1' },
    });

    expect(last()).toMatchObject({
      'sec-fetch-site': 'same-origin',
      'sec-fetch-mode': 'cors',
      'sec-fetch-dest': 'empty',
      accept: 'application/json',
    });
    expect(last()['upgrade-insecure-requests']).toBeUndefined();
    expect(last()['sec-fetch-user']).toBeUndefined();
  });

  it('presents an image of the same site and shortens the Referer to its origin', async () => {
    await send({
      url: 'https://cdn.site.test/cover.png',
      destination: 'image',
      initiator: 'https://www.site.test/work/1',
      headers: { Referer: 'https://www.site.test/work/1?tab=chapters' },
    });

    expect(last()).toMatchObject({
      'sec-fetch-site': 'same-site',
      'sec-fetch-mode': 'no-cors',
      'sec-fetch-dest': 'image',
      referer: 'https://www.site.test/',
      accept: 'image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8',
    });
  });

  it('keeps the farthest site of a redirect chain', async () => {
    sent.length = 0;
    await send({ url: 'https://site.test/elsewhere', destination: 'empty' });

    expect(sent.map((entry) => [entry.url, entry.headers.get('sec-fetch-site')])).toEqual([
      ['https://site.test/elsewhere', 'same-origin'],
      ['https://cdn.other.test/landed', 'cross-site'],
    ]);
  });

  it('leaves a request without a destination exactly as the source made it', async () => {
    await send({ url: 'https://site.test/plain', headers: { 'Sec-Fetch-Site': 'same-origin', Referer: 'https://site.test/work?id=1' } });

    expect(last()).toEqual({
      'sec-fetch-site': 'same-origin',
      referer: 'https://site.test/work?id=1',
      'user-agent': expect.any(String),
    });
  });
});
