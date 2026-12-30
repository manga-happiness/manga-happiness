import { afterEach, describe, expect, it } from 'vitest';
import { SourceError } from '@manga-happiness/extractor-sdk';
import type { AutomaticCheckPage, BrowserRequest, HttpWire, HttpWireRequest, SessionCookieInput } from '@manga-happiness/extractor-sdk';
import { createStandaloneContext, InMemorySessionStore, SessionManager, SolverAttemptError } from '../../index.js';
import type {
  BrowserController,
  BrowserIdentityBinding,
  RuntimeBrowser,
  RuntimeSession,
  SiteCheckBrowsers,
  SiteCheckOpening,
  SolverSkip,
  StandaloneContext,
} from '../../index.js';

const SITE = 'https://source.test';
const SHARED = 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36';
const FIREFOX = 'Mozilla/5.0 (X11; Linux x86_64; rv:159.0) Gecko/20100101 Firefox/159.0';

/** The site: it remembers how each request presented itself. */
class Site implements HttpWire {
  requests: { url: string; userAgent: string; cookie: string }[] = [];

  async send(request: HttpWireRequest): Promise<Response> {
    this.requests.push({
      url: request.url.href,
      userAgent: request.headers.get('user-agent') ?? '',
      cookie: request.headers.get('cookie') ?? '',
    });

    return new Response('ok', { headers: { 'content-type': 'text/plain', 'set-cookie': 'visit=v; Path=/' } });
  }

  async close(): Promise<void> {}
}

/** How each solver behaves: it opens and passes, opens and does not pass, or does not answer. */
class Checks implements SiteCheckBrowsers {
  available = true;
  openings: SiteCheckOpening[] = [];
  seeds: string[] = [];
  open_ = 0;
  most = 0;
  lose: ((reason: SourceError) => void) | undefined;
  passing: () => Promise<boolean> = async () => true;
  evaluate: () => unknown = () => null;
  cookies: SessionCookieInput[] = [
    { url: SITE, cookie: 'visit=v; Path=/' },
    { url: SITE, cookie: '__Host-reader=r; Path=/; Secure; HttpOnly' },
  ];

  constructor(private readonly list: { id: string; offline?: boolean }[]) {}

  async open(session: RuntimeSession, opening: SiteCheckOpening): ReturnType<SiteCheckBrowsers['open']> {
    this.openings.push({ ...opening, exclude: [...opening.exclude] });
    this.seeds.push(session.cookieHeader(SITE));
    const next = this.list.find(({ id }) => !opening.exclude.includes(id));

    if (!next) {
      throw new SolverAttemptError(undefined);
    }

    const solver = { id: next.id, name: next.id };

    if (next.offline) {
      throw new SolverAttemptError(solver, new SourceError('BROWSER_UNAVAILABLE', 'Offline'));
    }

    this.most = Math.max(this.most, ++this.open_);
    let closed = false;

    return {
      solver,
      browser: {
        userAgent: FIREFOX,
        page: {
          goto: async () => {},
          evaluate: async () => this.evaluate() as never,
          pass: () => this.passing(),
        },
        cookies: async () => this.cookies,
        onLost: (listener) => {
          this.lose = listener;

          return () => (this.lose = undefined);
        },
        close: async () => {
          if (!closed) {
            closed = true;
            this.open_--;
          }
        },
      },
    };
  }
}

/** The browser of a person, who always gets through. */
class Person implements BrowserController, BrowserIdentityBinding {
  opened: string[] = [];
  humanAvailable = true;

  async open(session: RuntimeSession): Promise<RuntimeBrowser> {
    this.opened.push(session.identity.userAgent);

    return {
      sessionId: session.id,
      generation: session.generation,
      closed: false,
      page: { goto: async () => {}, observeResources: () => () => {}, imageUrls: async () => [] },
      cookies: async () => [],
      showsChallenge: async () => false,
      syncCookies: async () => {},
      onLost: () => () => {},
      close: async () => {},
    };
  }

  async invalidate(): Promise<void> {}
}

describe('checks of the site in the browser of a solver', () => {
  let context: StandaloneContext;
  let site: Site;
  let checks: Checks;
  let person: Person;
  let outcomes: string[];
  let skips: SolverSkip['reason'][];
  let waits: Record<string, 'interactive' | 'background'>;

  async function open(list: ConstructorParameters<typeof Checks>[0], human = true): Promise<void> {
    site = new Site();
    checks = new Checks(list);
    person = new Person();
    person.humanAvailable = human;
    outcomes = [];
    skips = [];
    waits = {};
    context = await createStandaloneContext({
      sourceId: 'test.checks',
      wire: site,
      browser: person,
      siteChecks: checks,
      managedNetwork: {},
      managedUserAgent: SHARED,
      requestsPerSecond: 1000,
      pollIntervalMs: 2,
      timeoutMs: 2000,
      waitOf: (id) => (waits[id] ? { wait: waits[id] } : undefined),
      onSolver: ({ solver, use, outcome }) => outcomes.push(`${solver.id}:${use}:${outcome}`),
      onSolversSkipped: ({ reason }) => skips.push(reason),
    });
    await context.http.request({ url: `${SITE}/` });
  }

  afterEach(() => context.close());

  /** What a source does: it opens the page, passes the check the site asks for and answers what the site gave. */
  const through = async (page: AutomaticCheckPage): Promise<string> => {
    await page.goto(`${SITE}/chapter`);

    if (!(await page.pass('turnstile'))) {
      throw new SourceError('BROWSER_FAILED', 'The check did not pass');
    }

    return 'automatic';
  };
  const request = (
    automatic?: BrowserRequest<string>['automatic'],
    more: Partial<BrowserRequest<string>> = {},
  ): BrowserRequest<string> => ({
    url: `${SITE}/chapter`,
    origin: SITE,
    reason: 'Reader verification required',
    reference: {},
    timeoutMs: 1000,
    collect: async () => 'person',
    validate: (value) => value === 'automatic' || value === 'person',
    ...(automatic ? { automatic } : {}),
    ...more,
  });
  const resolve = (value: BrowserRequest<string>) => context.browser!.resolve(value);
  const automatic = { checks: ['turnstile'] as const, collect: through };
  const last = () => context.controls.snapshot().at(-1)!;

  it('passes without a person and gives the session the identity of the browser before the source goes on', async () => {
    await open([{ id: 's1' }]);
    const { generation, configuredGeneration } = context.session;

    await expect(resolve(request(automatic, { operationId: 'chapter' }))).resolves.toBe('automatic');
    // The source reads its scope now: what it authorizes belongs to the session as it is from here on.
    expect(context.sessionScope!.generation).toBe(generation + 1);
    expect(context.session.configuredGeneration).toBe(configuredGeneration);
    expect(context.session.userAgentOrigin).toBe('SOLVER');
    expect(checks.seeds).toEqual(['visit=v']);
    await context.http.request({ url: `${SITE}/image` });
    expect(site.requests.at(-1)).toMatchObject({ userAgent: FIREFOX });
    expect(site.requests.at(-1)!.cookie).toContain('__Host-reader=r');
    expect(person.opened).toEqual([]);
    expect(outcomes).toEqual(['s1:site-check:passed']);
    expect(skips).toEqual([]);
    expect(checks.open_).toBe(0);
    expect(last()).toMatchObject({ state: 'RESOLVED', endReason: 'RESOLVED' });
    // The retained result belongs to the new generation, so resuming the operation asks nobody again.
    await expect(context.browser!.getResult!('chapter', {})).resolves.toBe('automatic');
  });

  it('goes straight to a person, with the reason, when no solver can try', async () => {
    await open([{ id: 's1' }]);
    await expect(resolve(request())).resolves.toBe('person');
    checks.available = false;
    await expect(resolve(request(automatic))).resolves.toBe('person');
    checks.available = true;
    await context.controls.configure({
      expectedGeneration: context.session.generation,
      userAgent: 'Own/1',
      policy: 'fixed',
      replaceCookies: true,
    });
    await expect(resolve(request(automatic))).resolves.toBe('person');
    expect(checks.openings).toEqual([]);
    expect(person.opened).toEqual([SHARED, SHARED, 'Own/1']);
    expect(skips).toEqual(['NEEDS_PERSON', 'NO_SITE_CHECK_SOLVER', 'OWN_USER_AGENT']);
    await context.close();

    await open([]);
    await expect(resolve(request(automatic))).resolves.toBe('person');
    expect(skips).toEqual(['NO_SITE_CHECK_SOLVER']);
  });

  it('tries the next solver only while the check did not begin', async () => {
    await open([{ id: 's1', offline: true }, { id: 's2' }]);
    await expect(resolve(request(automatic))).resolves.toBe('automatic');
    expect(outcomes).toEqual(['s1:site-check:failed', 's2:site-check:passed']);
    expect(checks.openings.map(({ exclude }) => exclude)).toEqual([[], ['s1']]);
    await context.close();

    await open([{ id: 's1' }, { id: 's2' }]);
    checks.passing = async () => false;
    await expect(resolve(request(automatic))).resolves.toBe('person');
    expect(outcomes).toEqual(['s1:site-check:unpassed']);
    expect(checks.openings).toHaveLength(1);
    expect(person.opened).toEqual([SHARED]);
    // Nothing of a check that did not pass enters the session.
    expect(context.session.userAgentOrigin).toBe('SHARED');
    expect(context.session.cookieHeader(SITE)).toBe('visit=v');
    await context.close();

    await open([
      { id: 's1', offline: true },
      { id: 's2', offline: true },
    ]);
    await expect(resolve(request(automatic))).resolves.toBe('person');
    expect(outcomes).toEqual(['s1:site-check:failed', 's2:site-check:failed']);
    expect(skips).toEqual([]);
  });

  it('never takes a result that fails the criterion of the source', async () => {
    await open([{ id: 's1' }]);
    const invalid = { checks: ['turnstile'] as const, collect: async () => 'another chapter' };

    await expect(resolve(request(invalid))).resolves.toBe('person');
    expect(outcomes).toEqual(['s1:site-check:failed']);
    expect(context.session.userAgentOrigin).toBe('SHARED');
  });

  it('ends without a person when the site makes the visitor wait or refuses for good', async () => {
    await open([{ id: 's1' }, { id: 's2' }]);
    const pausedUntil = Date.now() + 1000;

    for (const [error, outcome] of [
      [new SourceError('SOURCE_LIMITED', 'Wait', { pausedUntil }), 'limited'],
      [new SourceError('HTTP_ERROR', 'Registered users only', { status: 403 }), 'failed'],
    ] as const) {
      outcomes = [];
      await expect(
        resolve(
          request({
            checks: ['turnstile'],
            collect: async () => {
              throw error;
            },
          }),
        ),
      ).rejects.toBe(error);
      expect(outcomes).toEqual([`s1:site-check:${outcome}`]);
      expect(last()).toMatchObject({ endReason: 'NO_LONGER_NEEDED', lastError: error.code });
    }

    expect(person.opened).toEqual([]);
    expect(checks.open_).toBe(0);
  });

  it('serves the operations of a session one by one, whoever waits on screen first', async () => {
    await open([{ id: 's1' }]);
    const order: string[] = [];
    let release = () => {};
    const held = new Promise<void>((done) => (release = done));
    const named = (id: string, hold = false) =>
      request(
        {
          checks: ['turnstile'],
          collect: async () => {
            order.push(id);

            if (hold) {
              await held;
            }

            return 'automatic';
          },
        },
        { operationId: id },
      );

    waits = { running: 'background', download: 'background', reader: 'interactive' };
    const all = [resolve(named('running', true)), resolve(named('download')), resolve(named('reader'))];

    await expect.poll(() => order).toEqual(['running']);
    release();
    await expect(Promise.all(all)).resolves.toEqual(['automatic', 'automatic', 'automatic']);
    expect(order).toEqual(['running', 'reader', 'download']);
    expect(checks.most).toBe(1);
    expect(checks.openings.map(({ wait }) => wait.wait)).toEqual(['background', 'interactive', 'background']);
  });

  it('closes the browser and frees the way when the reader leaves', async () => {
    await open([{ id: 's1' }]);
    const leaving = new AbortController();
    const waiting = resolve(
      request({ checks: ['turnstile'], collect: () => new Promise(() => {}) }, { signal: leaving.signal, operationId: 'gone' }),
    );

    await expect.poll(() => checks.open_).toBe(1);
    leaving.abort(new Error('left'));
    await expect(waiting).rejects.toThrow('left');
    await expect.poll(() => checks.open_).toBe(0);
    expect(person.opened).toEqual([]);
    await expect(resolve(request(automatic))).resolves.toBe('automatic');
  });

  it('goes to a person when the browser is lost during the check, and to the next solver before it', async () => {
    await open([{ id: 's1' }, { id: 's2' }]);
    checks.passing = () => new Promise(() => setTimeout(() => checks.lose?.(new SourceError('BROWSER_LOST', 'Lost')), 5));
    await expect(resolve(request(automatic))).resolves.toBe('person');
    expect(outcomes).toEqual(['s1:site-check:unpassed']);

    outcomes = [];
    let first = true;
    const collect = async (page: AutomaticCheckPage) => {
      if (first) {
        first = false;
        setTimeout(() => checks.lose?.(new SourceError('BROWSER_LOST', 'Lost')), 5);

        return new Promise<string>(() => {});
      }

      return page.evaluate<string>('() => 1');
    };

    checks.evaluate = () => 'automatic';
    await expect(resolve(request({ checks: ['turnstile'], collect }))).resolves.toBe('automatic');
    expect(outcomes).toEqual(['s1:site-check:failed', 's2:site-check:passed']);
  });

  it('refuses a check the source did not declare, without touching the page', async () => {
    await open([{ id: 's1' }]);
    checks.passing = async () => expect.fail('The page was asked to pass it');
    await expect(resolve(request({ checks: ['other' as never], collect: through }))).resolves.toBe('person');
    expect(outcomes).toEqual(['s1:site-check:failed']);
  });

  it('works where nobody can drive a browser, and says so when it does not pass', async () => {
    await open([{ id: 's1' }], false);
    await expect(resolve(request(automatic))).resolves.toBe('automatic');
    expect(context.controls.snapshot()).toEqual([]);
    checks.passing = async () => false;
    await expect(resolve(request(automatic))).rejects.toMatchObject({ code: 'BROWSER_UNAVAILABLE' });
    await expect(resolve(request())).rejects.toMatchObject({ code: 'BROWSER_UNAVAILABLE' });
  });

  it('keeps the identity across a restart of the runner', async () => {
    const store = new InMemorySessionStore();
    const scope = { sourceId: 'test.checks', accountId: 'default', networkKey: 'direct' };
    const options = { managedNetwork: {}, managedUserAgent: SHARED };
    const before = await new SessionManager(store).open(scope, options);

    await before.adoptSolution(FIREFOX, [{ url: SITE, cookie: '__Host-reader=r; Path=/; Secure; HttpOnly' }]);
    const after = await new SessionManager(store).open(scope, options);

    expect(after.identity.userAgent).toBe(FIREFOX);
    expect(after.cookieHeader(SITE)).toBe('__Host-reader=r');
    await open([]);
  });
});
