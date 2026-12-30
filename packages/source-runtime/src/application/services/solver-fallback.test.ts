import { afterEach, describe, expect, it } from 'vitest';
import { SourceError } from '@manga-happiness/extractor-sdk';
import type { Clock, HttpRequest, HttpWire, HttpWireRequest } from '@manga-happiness/extractor-sdk';
import { createStandaloneContext, SolverAttemptError } from '../../index.js';
import type {
  BrowserController,
  BrowserIdentityBinding,
  RuntimeBrowser,
  RuntimeSession,
  SolverClient,
  SolverIdentityResult,
  SolverPage,
  SolverPageRequest,
  SolverReport,
  SolverRequest,
  SolverSkip,
  StandaloneContext,
} from '../../index.js';

const SITE = 'https://source.test';
const CDN = 'https://cdn.source.test';
const SHARED = 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36';
const FIREFOX = 'Mozilla/5.0 (X11; Linux x86_64; rv:159.0) Gecko/20100101 Firefox/159.0';

/**
 * How a solver ends: `good` gets the server through, `refused` solves a challenge in vain, `clear` sees the site
 * without a challenge and does not help either, `offline` does not answer.
 */
type Outcome = 'good' | 'refused' | 'clear' | 'offline';

/** The site: it challenges every request without the clearance of a solution it accepts, except on its CDN. */
class Site implements HttpWire {
  requests: { url: string; userAgent: string; cookie: string }[] = [];
  open = false;
  /** Runs while a request is on its way, before the site answers it. */
  travelling: (path: string) => Promise<void> = async () => {};
  status = 200;

  async send(request: HttpWireRequest): Promise<Response> {
    const cookie = request.headers.get('cookie') ?? '';

    this.requests.push({ url: request.url.href, userAgent: request.headers.get('user-agent') ?? '', cookie });

    await this.travelling(request.url.pathname);

    if (!this.open && request.url.origin !== CDN && !cookie.includes('cf_clearance=good')) {
      return new Response('<html>challenge</html>', { status: 403, headers: { 'cf-mitigated': 'challenge', 'content-type': 'text/html' } });
    }

    return new Response(`direct ${request.url.pathname}`, { status: this.status, headers: { 'content-type': 'text/plain' } });
  }

  async close(): Promise<void> {}
}

class Solvers implements SolverClient {
  solved: string[] = [];
  /** The User-Agent of each solver, Firefox unless it says otherwise. */
  userAgents: Record<string, string> = {};
  asked: SolverPageRequest[] = [];
  page: (request: SolverPageRequest) => SolverPage | Promise<SolverPage> = (request) => ({
    url: request.url,
    status: 200,
    contentType: 'text/plain',
    body: `delivered ${new URL(request.url).pathname}`,
    cookies: [
      { url: request.url, cookie: 'theme=dark; Path=/' },
      { url: request.url, cookie: 'cf_clearance=good; Path=/; Secure' },
    ],
  });

  constructor(private readonly list: { id: string; outcome: Outcome }[]) {}

  async solve(session: RuntimeSession, request: SolverRequest): Promise<SolverIdentityResult> {
    const next = this.list.find(({ id }) => !request.exclude?.includes(id));

    if (!next) {
      throw new SolverAttemptError(undefined);
    }

    const solver = { id: next.id, name: next.id };

    this.solved.push(next.id);

    if (next.outcome === 'offline') {
      throw new SolverAttemptError(solver, new SourceError('HTTP_ERROR', 'Offline'));
    }

    return {
      generation: session.generation,
      userAgent: this.userAgents[next.id] ?? FIREFOX,
      networkKey: session.scope.networkKey,
      challenge: next.outcome !== 'clear',
      cookies:
        next.outcome === 'clear'
          ? []
          : [{ url: request.url, cookie: `cf_clearance=${next.outcome === 'good' ? 'good' : 'refused'}; Path=/; Secure` }],
      solver,
    };
  }

  async deliver(_session: RuntimeSession, request: SolverPageRequest): Promise<SolverPage> {
    this.asked.push(request);

    return this.page(request);
  }
}

/** A browser a person drives: it records the User-Agent it presents, and [solve] makes the site accept the server. */
class PersonBrowsers implements BrowserController, BrowserIdentityBinding {
  opened: { userAgent: string; sharesClearance: boolean }[] = [];
  solve: () => void = () => {};

  async open(session: RuntimeSession): Promise<RuntimeBrowser> {
    this.opened.push({ userAgent: session.baseUserAgent, sharesClearance: session.cookieHeader(SITE).includes('cf_clearance') });
    this.solve();

    return {
      sessionId: session.id,
      generation: session.generation,
      closed: false,
      page: { goto: async () => {}, observeResources: () => () => {}, imageUrls: async () => [] },
      cookies: async () => [],
      showsChallenge: async () => true,
      syncCookies: async () => {},
      onLost: () => () => {},
      close: async () => {},
    };
  }

  async invalidate(): Promise<void> {}
}

describe('challenge solvers in order', () => {
  let context: StandaloneContext;
  let site: Site;
  let solvers: Solvers;
  let browsers: PersonBrowsers;
  let reports: Pick<SolverReport, 'solver' | 'outcome'>[];
  let skips: SolverSkip[];
  let time: number;
  let allowed: boolean;

  async function open(outcomes: Outcome[], delivers = false): Promise<void> {
    site = new Site();
    solvers = new Solvers(outcomes.map((outcome, index) => ({ id: `s${index + 1}`, outcome })));
    browsers = new PersonBrowsers();
    reports = [];
    skips = [];
    time = 1_000_000;
    allowed = delivers;
    // Waits advance the clock, so the request limits and the polling of a person's verification move on.
    const clock: Clock = {
      now: () => time,
      sleep: async (ms) => {
        time += ms;
        await new Promise((resolve) => setTimeout(resolve, 1));
      },
    };

    context = await createStandaloneContext({
      sourceId: 'test.fallback',
      wire: site,
      solver: solvers,
      browser: browsers,
      clock,
      managedNetwork: {},
      managedUserAgent: SHARED,
      requestsPerSecond: 1000,
      pollIntervalMs: 2,
      timeoutMs: 300,
      pageDelivery: () => allowed,
      onSolver: ({ solver, outcome }) => reports.push({ solver, outcome }),
      onSolversSkipped: (skip) => skips.push(skip),
    });
  }

  /** An operation of the source, repeated by the recovery as a real one is. */
  async function get(request: string | HttpRequest, signal?: AbortSignal): Promise<string> {
    const operation = async () => {
      const response = await context.http.request(typeof request === 'string' ? { url: request } : request);

      if (!response.ok) {
        throw new SourceError('HTTP_ERROR', 'Not found', { status: response.status });
      }

      return response.text();
    };

    try {
      return await operation();
    } catch (error) {
      if (!(error instanceof SourceError) || error.code !== 'CHALLENGE') {
        throw error;
      }

      return context.recovery!.recover(error, operation, signal ? { signal } : {});
    }
  }

  const outcomes = () => reports.map(({ solver, outcome }) => `${solver.id}:${outcome}`);
  const ending = () => context.controls.snapshot().at(-1);

  afterEach(() => context.close());

  it('goes on to the next solver when one does not answer', async () => {
    await open(['offline', 'good']);

    await expect(get(`${SITE}/search`)).resolves.toBe('direct /search');
    expect(outcomes()).toEqual(['s1:failed', 's2:resolved']);
    expect(browsers.opened).toEqual([]);
    expect(context.session.status).toBe('ACTIVE');
    expect(context.session.userAgentOrigin).toBe('SOLVER');
    expect(site.requests.at(-1)!.userAgent).toBe(FIREFOX);
  });

  it.each(['refused', 'clear'] as const)('goes on to the next solver when the site refuses a solution (%s)', async (first) => {
    await open([first, 'good']);

    await expect(get(`${SITE}/search`)).resolves.toBe('direct /search');
    expect(outcomes()).toEqual(['s1:refused', 's2:resolved']);
    expect(browsers.opened).toEqual([]);
  });

  it('goes on with the identity of each solution, and only a configured one counts as another', async () => {
    await open(['refused', 'good']);
    solvers.userAgents.s1 = SHARED.replace('159', '158');
    const { generation, configuredGeneration } = context.session;

    await expect(get(`${SITE}/search`)).resolves.toBe('direct /search');
    // Each solver brought its own User-Agent, so the session changed twice without anyone configuring it.
    expect(context.session.generation).toBe(generation + 2);
    expect(context.session.configuredGeneration).toBe(configuredGeneration);
    await context.controls.configure({
      expectedGeneration: context.session.generation,
      userAgent: 'Own/1',
      policy: 'fixed',
      replaceCookies: true,
    });
    expect(context.session.configuredGeneration).toBe(configuredGeneration + 1);
  });

  it('repeats a request the solution of another one overtook, without a verification of its own', async () => {
    await open(['good', 'good']);
    let arrive = () => {};
    const slow = new Promise<void>((resolve) => (arrive = resolve));

    site.travelling = async (path) => (path === '/slow' ? slow : undefined);
    const overtaken = get(`${SITE}/slow`);

    await expect.poll(() => site.requests.length).toBe(1);
    await expect(get(`${SITE}/search`)).resolves.toBe('direct /search');
    arrive();
    await expect(overtaken).resolves.toBe('direct /slow');
    expect(solvers.solved).toEqual(['s1']);
    expect(site.requests.at(-1)).toMatchObject({ url: `${SITE}/slow`, userAgent: FIREFOX });
  });

  it('tries no other solver once a solution shows an error that is not the challenge', async () => {
    await open(['good', 'good']);
    site.status = 404;

    await expect(get(`${SITE}/gone`)).rejects.toMatchObject({ code: 'HTTP_ERROR', details: { status: 404 } });
    expect(solvers.solved).toEqual(['s1']);
    expect(outcomes()).toEqual(['s1:resolved']);
  });

  it('calls a person once with the browser User-Agent after every solver failed', async () => {
    await open(['offline', 'refused']);
    browsers.solve = () => (site.open = true);

    await expect(get(`${SITE}/search`)).resolves.toBe('direct /search');
    expect(solvers.solved).toEqual(['s1', 's2']);
    // Neither the browser nor the check that follows claims to be the solver's Firefox.
    expect(browsers.opened).toEqual([{ userAgent: SHARED, sharesClearance: false }]);
    expect(site.requests.at(-1)!.userAgent).toBe(SHARED);
    expect(ending()).toMatchObject({ endReason: 'RESOLVED' });
  });

  it('says why no solver was asked, and nothing when one was', async () => {
    await open(['good']);
    await expect(
      context.browser!.resolve({
        url: `${SITE}/reader`,
        origin: SITE,
        reason: 'Reader verification required',
        reference: {},
        timeoutMs: 300,
        collect: async () => 'reader data',
        validate: (value) => value === 'reader data',
      }),
    ).resolves.toBe('reader data');
    expect(solvers.solved).toEqual([]);
    expect(browsers.opened).toHaveLength(1);
    expect(skips).toEqual([{ sourceId: 'test.fallback', reason: 'NEEDS_PERSON' }]);

    await expect(get(`${SITE}/search`)).resolves.toBe('direct /search');
    expect(solvers.solved).toEqual(['s1']);
    expect(skips).toHaveLength(1);
    await context.close();

    await open(['good']);
    browsers.solve = () => (site.open = true);
    await context.controls.configure({
      expectedGeneration: context.session.generation,
      userAgent: 'Own/1',
      policy: 'fixed',
      replaceCookies: true,
    });
    await expect(get(`${SITE}/search`)).resolves.toBe('direct /search');
    expect(solvers.solved).toEqual([]);
    expect(skips).toEqual([{ sourceId: 'test.fallback', reason: 'OWN_USER_AGENT' }]);
  });

  it('says that the site blocks the server only when no solver that opened it met a challenge', async () => {
    await open(['clear', 'offline', 'clear']);
    await expect(get(`${SITE}/search`)).rejects.toMatchObject({ code: 'SERVER_BLOCKED' });
    expect(solvers.solved).toEqual(['s1', 's2', 's3']);
    expect(browsers.opened).toEqual([]);
    expect(context.session.userAgentOrigin).toBe('SHARED');
    await context.close();

    await open(['clear', 'refused']);
    await expect(get(`${SITE}/search`)).rejects.toMatchObject({ code: 'INTERVENTION_EXPIRED' });
    expect(browsers.opened).toHaveLength(1);
  });

  it('delivers the pages through the first solver that opened the site, before a person', async () => {
    await open(['offline', 'refused', 'clear'], true);

    await expect(Promise.all([get(`${SITE}/work`), get(`${SITE}/chapters`)])).resolves.toEqual(['delivered /work', 'delivered /chapters']);
    expect(outcomes()).toEqual(['s1:failed', 's2:refused', 's3:refused', 's2:delivered', 's2:delivered']);
    expect(browsers.opened).toEqual([]);
    expect(ending()).toMatchObject({ state: 'RESOLVED', endReason: 'PAGES_DELIVERED', sessionValidated: false });
    // The session has no access of its own, keeps the site's cookies and never the solver's clearance.
    expect(context.session.status).toBe('UNVALIDATED');
    expect(context.session.userAgentOrigin).toBe('SHARED');
    expect(context.session.cookieHeader(SITE)).toBe('theme=dark');
    expect(context.controls.pageDelivery()).toMatchObject({ solver: { id: 's2', name: 's2' } });

    // Later requests ask the site first and then the solver, without another verification.
    const before = site.requests.length;

    await expect(get(`${SITE}/pages`)).resolves.toBe('delivered /pages');
    expect(site.requests.length).toBe(before + 1);
    expect(solvers.solved).toHaveLength(3);
    site.open = true;
    await expect(get(`${SITE}/pages`)).resolves.toBe('direct /pages');
    expect(solvers.asked).toHaveLength(3);
  });

  it('delivers nothing unless the source allows it', async () => {
    await open(['clear']);
    await expect(get(`${SITE}/work`)).rejects.toMatchObject({ code: 'SERVER_BLOCKED' });
    expect(solvers.asked).toEqual([]);
    expect(context.controls.pageDelivery()).toBeUndefined();

    // Allowing it ends the pause of the source's verifications at once.
    allowed = true;
    await expect(get(`${SITE}/work`)).resolves.toBe('delivered /work');

    allowed = false;
    await expect(get(`${SITE}/work`)).rejects.toMatchObject({ code: 'SERVER_BLOCKED' });
    expect(solvers.asked).toHaveLength(1);
  });

  it('tries the solvers again after the delivery window', async () => {
    await open(['clear'], true);
    await get(`${SITE}/work`);
    time += 19 * 60 * 1000;
    await get(`${SITE}/work`);
    expect(solvers.solved).toHaveLength(1);
    time += 60 * 1000;
    await get(`${SITE}/work`);
    expect(solvers.solved).toHaveLength(2);
  });

  it('never asks a solver for an image, and leaves the ones of an open CDN alone', async () => {
    await open(['clear'], true);
    await get(`${SITE}/pages`);
    await expect(get({ url: `${CDN}/1.jpg`, destination: 'image' })).resolves.toBe('direct /1.jpg');
    await expect(get({ url: `${SITE}/1.jpg`, destination: 'image' })).rejects.toMatchObject({ code: 'SERVER_BLOCKED' });
    // The refused image tried no solver again and left the pages as they were.
    expect(solvers.solved).toEqual(['s1']);
    await expect(get(`${SITE}/pages`)).resolves.toBe('delivered /pages');
    expect(solvers.asked.map(({ url }) => url)).toEqual([`${SITE}/pages`, `${SITE}/pages`]);
  });

  it('calls a person for a refused image when a solver met a challenge, while pages keep coming', async () => {
    await open(['refused'], true);
    await get(`${SITE}/pages`);
    const image = get({ url: `${SITE}/1.jpg`, destination: 'image' });

    await expect.poll(() => browsers.opened.length).toBe(1);
    await expect(get(`${SITE}/pages`)).resolves.toBe('delivered /pages');
    site.open = true;
    await expect(image).resolves.toBe('direct /1.jpg');
    expect(solvers.solved).toEqual(['s1']);
    // The person got the server through: nothing needs a solver anymore.
    expect(context.controls.pageDelivery()).toBeUndefined();
  });

  it.each([
    ['clear', 'SERVER_BLOCKED', 0],
    ['refused', 'INTERVENTION_EXPIRED', 1],
  ] as const)('never turns a failed delivery into an empty page (%s)', async (outcome, code, people) => {
    await open([outcome], true);
    await get(`${SITE}/work`);
    solvers.page = () => {
      throw new SolverAttemptError({ id: 's1', name: 's1' }, new Error('timeout'));
    };
    const asked = solvers.asked.length;

    await expect(get(`${SITE}/search`)).rejects.toMatchObject({ code });
    expect(browsers.opened).toHaveLength(people);
    // One request reached the solver: waiting for a person never repeats it.
    expect(solvers.asked.length).toBe(asked + 1);
    expect(outcomes().at(-1)).toBe('s1:undelivered');
    expect(solvers.solved).toEqual(['s1']);
  });

  it('takes the pages from the next solver that opened the site when the first does not deliver them', async () => {
    await open(['offline', 'refused', 'clear'], true);
    const deliver = solvers.page;

    solvers.page = (request) => {
      if (request.solver === 's2') {
        throw new SolverAttemptError(undefined);
      }

      return deliver(request);
    };
    await expect(get(`${SITE}/work`)).resolves.toBe('delivered /work');
    await expect(get(`${SITE}/chapters`)).resolves.toBe('delivered /chapters');
    // Asked once for the site, not for each of its pages, and never reported as a failure of its own.
    expect(solvers.asked.map(({ solver }) => solver)).toEqual(['s2', 's3', 's3']);
    expect(outcomes()).toEqual(['s1:failed', 's2:refused', 's3:refused', 's3:delivered', 's3:delivered']);
    expect(context.controls.pageDelivery()).toMatchObject({ solver: { id: 's3' } });
  });

  it.each([
    ['clear', 'SERVER_BLOCKED', 0],
    ['refused', 'INTERVENTION_EXPIRED', 1],
  ] as const)('ends as usual when no solver that opened the site delivers pages (%s)', async (outcome, code, people) => {
    await open([outcome], true);
    solvers.page = () => {
      throw new SolverAttemptError(undefined);
    };
    await expect(get(`${SITE}/work`)).rejects.toMatchObject({ code });
    expect(browsers.opened).toHaveLength(people);
    expect(solvers.asked).toHaveLength(1);
    expect(context.controls.pageDelivery()).toBeUndefined();
    expect(outcomes()).toEqual(['s1:refused']);
  });

  it('stops delivering when the solver leaves the list', async () => {
    await open(['clear'], true);
    await get(`${SITE}/work`);
    solvers.page = () => {
      throw new SolverAttemptError(undefined);
    };
    await expect(get(`${SITE}/work`)).rejects.toBeInstanceOf(SourceError);
    expect(context.controls.pageDelivery()).toBeUndefined();
  });

  it('delivers forms as they are, and no request the solver would change', async () => {
    await open(['clear'], true);
    await get(`${SITE}/work`);
    const type = 'application/x-www-form-urlencoded; charset=UTF-8';

    await expect(
      get({
        url: `${SITE}/ajax`,
        method: 'POST',
        body: 'action=chapters',
        headers: { 'content-type': type, 'x-requested-with': 'XMLHttpRequest' },
      }),
    ).resolves.toBe('delivered /ajax');
    expect(solvers.asked.at(-1)).toMatchObject({ method: 'POST', form: 'action=chapters' });
    // The runner hands the body of a source over as bytes.
    await get({ url: `${SITE}/ajax`, method: 'POST', body: new TextEncoder().encode('q=caf%C3%A9'), headers: { 'content-type': type } });
    expect(solvers.asked.at(-1)).toMatchObject({ method: 'POST', form: 'q=caf%C3%A9' });
    const asked = solvers.asked.length;

    for (const request of [
      { url: `${SITE}/api`, headers: { authorization: 'Bearer token' } },
      { url: `${SITE}/api`, method: 'POST', body: '{}', headers: { 'content-type': 'application/json' } },
      { url: `${SITE}/api`, method: 'POST', body: '', headers: { 'content-type': type } },
      { url: `${SITE}/api`, method: 'POST', body: new Uint8Array([0xff, 0xfe]), headers: { 'content-type': type } },
      { url: `${SITE}/api`, method: 'HEAD' },
    ]) {
      await expect(get(request)).rejects.toMatchObject({ code: 'SERVER_BLOCKED' });
    }

    expect(solvers.asked.length).toBe(asked);
  });

  it('counts a redirect the source does not allow as a refusal, never as the page', async () => {
    await open(['clear'], true);
    await get(`${SITE}/work`);
    solvers.page = (request) => ({ url: `${SITE}/login`, status: 200, contentType: 'text/html', body: request.url, cookies: [] });

    await expect(get({ url: `${SITE}/work`, redirect: 'error' })).rejects.toMatchObject({ code: 'SERVER_BLOCKED' });
    // A request that follows redirects gets the page and the address it ended at.
    const response = await context.http.request({ url: `${SITE}/work` });

    expect(response.url).toBe(`${SITE}/login`);
  });
});
