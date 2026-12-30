import { describe, expect, it } from 'vitest';
import { FlareSolverrClient, InMemorySessionStore, parseStandaloneConfig, SessionManager, SolverAttemptError } from '../../index.js';
import type { RuntimeSession } from '../../index.js';
import { SolverChain } from './solver-chain.js';

const URL_ = 'https://source.test/work?id=1';

async function session(proxy?: string): Promise<RuntimeSession> {
  const opened = await new SessionManager(new InMemorySessionStore()).open(
    { sourceId: 'test.chain', accountId: 'default', networkKey: 'direct' },
    { identity: { userAgent: 'Chrome/159', policy: 'allow-joint-update', ...(proxy ? { proxy } : {}) } },
  );

  await opened.mergeCookies(URL_, ['cf_clearance=refused; Path=/', '__cf_bm=bound; Path=/', 'theme=dark; Path=/'], opened.generation);

  return opened;
}

/** A solver of the FlareSolverr protocol whose answer is [solution], or that does not answer at all. */
function solver(id: string, solution?: Record<string, unknown>) {
  const asked: Record<string, unknown>[] = [];
  const client = new FlareSolverrClient({
    endpoint: `http://${id}:8191`,
    networkKey: 'direct',
    timeoutMs: 60000,
    fetch: async (_url, init) => {
      asked.push(JSON.parse(String(init?.body)) as Record<string, unknown>);

      if (!solution) {
        throw new TypeError('fetch failed');
      }

      return Response.json({
        status: 'ok',
        message: '',
        solution: { url: URL_, status: 200, userAgent: `${id}/1`, cookies: [], ...solution },
      });
    },
  });

  return { asked, entry: { solver: { id, name: id }, client } };
}

describe('standalone solver chain', () => {
  it('asks the first solver left and shares what remains of the deadline', async () => {
    const [offline, second, third] = [solver('first'), solver('second', {}), solver('third', {})];
    const chain = new SolverChain([offline.entry, second.entry, third.entry]);
    const target = await session();
    const request = { interventionId: 'verification', url: URL_, timeoutMs: 90000 };

    await expect(chain.solve(target, request)).rejects.toMatchObject({ solver: { id: 'first' } });
    expect(offline.asked[0]!.maxTimeout).toBe(30000);

    const solution = await chain.solve(target, { ...request, timeoutMs: 60000, exclude: ['first'] });

    expect(solution).toMatchObject({ solver: { id: 'second' }, userAgent: 'second/1', challenge: false });
    expect(second.asked[0]!.maxTimeout).toBe(30000);

    // Background waits use the limit of the solver itself.
    await chain.solve(target, { interventionId: 'verification', url: URL_, exclude: ['first', 'second'] });
    expect(third.asked[0]!.maxTimeout).toBe(60000);

    const none = await chain.solve(target, { ...request, exclude: ['first', 'second', 'third'] }).catch((error: unknown) => error);

    expect(none).toBeInstanceOf(SolverAttemptError);
    expect(none).toMatchObject({ solver: undefined });
  });

  it('requests pages as the source did, with every cookie but the refused verification', async () => {
    const page = solver('page', { response: '<html><head></head><body>Work</body></html>', cookies: [{ name: 'seen', value: '1' }] });
    const chain = new SolverChain([page.entry]);
    const target = await session('http://user:pass@proxy.test:3128');

    await expect(chain.deliver(target, { solver: 'page', url: URL_, method: 'GET', priority: 'interactive' })).resolves.toEqual({
      url: URL_,
      status: 200,
      contentType: 'text/html; charset=utf-8',
      body: '<html><head></head><body>Work</body></html>',
      cookies: [{ url: URL_, cookie: 'seen=1; Path=/' }],
    });
    await chain.deliver(target, { solver: 'page', url: URL_, method: 'POST', form: 'action=chapters&id=1', priority: 'background' });
    expect(page.asked).toMatchObject([
      { cmd: 'request.get', url: URL_, cookies: [{ name: 'theme' }], proxy: { url: 'http://proxy.test:3128', username: 'user' } },
      { cmd: 'request.post', url: URL_, postData: 'action=chapters&id=1', cookies: [{ name: 'theme' }] },
    ]);
    expect(page.asked[0]).not.toHaveProperty('postData');
    await expect(chain.deliver(target, { solver: 'gone', url: URL_, method: 'GET', priority: 'interactive' })).rejects.toMatchObject({
      solver: undefined,
    });

    const challenges = new SolverChain([{ ...page.entry, pages: false }]);

    await expect(challenges.deliver(target, { solver: 'page', url: URL_, method: 'GET', priority: 'interactive' })).rejects.toMatchObject({
      solver: undefined,
    });
  });

  it.each([
    // FlareSolverr 3.5.2 answers with the DOM of Chromium, which shows JSON as the text of a page.
    [
      'the page Chromium shows for JSON',
      '<html><head><meta name="color-scheme" content="light dark"><meta charset="utf-8"></head><body><pre>{"title":"A &amp; B &lt;1&gt;","items":[1]}</pre><div class="json-formatter-container"></div></body></html>',
      200,
      { contentType: 'application/json', body: '{"title":"A & B <1>","items":[1]}' },
    ],
    // Trawl 2.0.1 answers with the text of the site and its real status.
    ['the JSON itself', '\n[{"id":1}]', 200, { contentType: 'application/json', body: '[{"id":1}]' }],
    [
      'a page with its status',
      '<!doctype html><html><body>Gone</body></html>',
      404,
      { contentType: 'text/html; charset=utf-8', status: 404 },
    ],
    ['plain text', 'Pong', 200, { contentType: 'text/plain; charset=utf-8', body: 'Pong' }],
    [
      'a page that only quotes JSON',
      '<html><head></head><body><pre>{"a":1}</pre><p>x</p></body></html>',
      200,
      { contentType: 'text/html; charset=utf-8' },
    ],
  ])('reads %s', async (_name, response, status, expected) => {
    const page = await solver('page', { response, status }).entry.client.page(await session(), { url: URL_, method: 'GET' });

    expect(page).toMatchObject(expected);
  });

  it.each([
    ['nothing', ''],
    ['no page at all', undefined],
    [
      'the challenge itself',
      '<html><head><title>Just a moment...</title></head><body><script>window._cf_chl_opt = {cvId: "3"};</script></body></html>',
    ],
    ['more than 8 MiB', 'x'.repeat(8 * 1024 * 1024 + 1)],
  ])('refuses %s instead of a page', async (_name, response) => {
    const page = solver('page', { ...(response !== undefined ? { response } : {}) }).entry.client.page(await session(), {
      url: URL_,
      method: 'GET',
    });

    await expect(page).rejects.toMatchObject({ code: 'INVALID_RESPONSE' });
  });

  it('reads the list from a standalone configuration, never next to the short form', () => {
    const base = { version: 1, sourceId: 'test.chain' };
    const solvers = [
      { endpoint: 'http://a:8191', name: 'FlareSolverr' },
      { endpoint: 'http://b:8191', timeoutMs: 30000 },
    ];

    expect(parseStandaloneConfig({ ...base, solvers, pageDelivery: true })).toMatchObject({ solvers, pageDelivery: true });
    const trawl = { endpoint: 'http://a:8191', service: 'TRAWL' };

    for (const scopes of [undefined, ['SITE_CHECKS'], ['CHALLENGES', 'PAGES', 'SITE_CHECKS']]) {
      expect(() => parseStandaloneConfig({ ...base, solvers: [{ ...trawl, ...(scopes ? { scopes } : {}) }] })).not.toThrow();
    }

    for (const refused of [
      { ...trawl, service: 'OTHER' },
      { ...trawl, scopes: [] },
      { ...trawl, scopes: ['PAGES'] },
      { ...trawl, scopes: ['EVERYTHING'] },
      { endpoint: 'http://a:8191', scopes: ['SITE_CHECKS'] },
    ]) {
      expect(() => parseStandaloneConfig({ ...base, solvers: [refused] }), JSON.stringify(refused)).toThrow('scopes');
    }

    expect(() => parseStandaloneConfig({ ...base, solvers, flareSolverr: { endpoint: 'http://c:8191' } })).toThrow('not both');
    expect(() => parseStandaloneConfig({ ...base, solvers: [{ name: 'without an endpoint' }] })).toThrow();
    expect(() => parseStandaloneConfig({ ...base, pageDelivery: 'yes' })).toThrow();
  });
});
