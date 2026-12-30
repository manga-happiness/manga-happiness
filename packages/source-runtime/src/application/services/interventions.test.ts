import { describe, expect, it } from 'vitest';
import { SourceError } from '@manga-happiness/extractor-sdk';
import type { Clock } from '@manga-happiness/extractor-sdk';
import { PlaywrightBrowserController, SessionManager, StandaloneRecovery, InMemorySessionStore } from '../../index.js';
import type { InterventionSnapshot, RuntimeBrowser, RuntimeSession } from '../../index.js';
import { AutomaticRecovery } from './automatic-recovery.js';

class ControlledBrowsers extends PlaywrightBrowserController {
  opens = 0;
  active = 0;
  peak = 0;
  /** Whether the open page shows a challenge a person could solve. */
  challengeShown = true;
  private controls = new Map<string, { browser: RuntimeBrowser; lose(): void }>();

  override async open(session: RuntimeSession): Promise<RuntimeBrowser> {
    this.opens++;
    this.active++;
    this.peak = Math.max(this.peak, this.active);
    let closed = false;
    const listeners = new Set<() => void>();
    const close = () => {
      if (!closed) {
        closed = true;
        this.active--;
      }
    };
    const browser: RuntimeBrowser = {
      sessionId: session.id,
      generation: session.generation,
      get closed() {
        return closed;
      },
      page: {
        async goto() {},
        observeResources() {
          return () => {};
        },
        async imageUrls() {
          return [];
        },
      },
      async cookies() {
        return [];
      },
      showsChallenge: async () => this.challengeShown,
      async syncCookies() {},
      async close() {
        close();
      },
      onLost(listener) {
        listeners.add(listener);

        return () => listeners.delete(listener);
      },
    };

    this.controls.set(session.id, {
      browser,
      lose() {
        close();

        for (const listener of listeners) {
          listener();
        }
      },
    });

    return browser;
  }

  lose(sessionId: string): void {
    this.controls.get(sessionId)!.lose();
  }

  override async invalidate(id: string): Promise<void> {
    await this.controls.get(id)?.browser.close();
  }

  override async close(): Promise<void> {
    await Promise.all([...this.controls.values()].map(({ browser }) => browser.close()));
  }
}

const blocked = new SourceError('CHALLENGE', 'Controlled block', {
  url: 'https://source.test/api',
});
const sessionFor = (manager: SessionManager, sourceId: string) => manager.open({ sourceId, accountId: 'default', networkKey: 'direct' });

it('starts another verification for an operation that comes while a finished one still closes', async () => {
  const session = await sessionFor(new SessionManager(new InMemorySessionStore()), 'test.closing');
  const browsers = new ControlledBrowsers();
  const open = browsers.open.bind(browsers);
  let release = () => {};
  let closing = false;
  const held = new Promise<void>((resolve) => (release = resolve));

  browsers.open = async (opening) => {
    const browser = await open(opening);
    const close = browser.close.bind(browser);

    if (browsers.opens === 1) {
      browser.close = async () => {
        closing = true;
        await held;
        await close();
      };
    }

    return browser;
  };
  const recovery = new StandaloneRecovery(browsers, undefined, { pollIntervalMs: 5 });

  await expect(recovery.recover(session, blocked, async () => 'first')).resolves.toBe('first');
  await expect.poll(() => closing).toBe(true);
  const second = recovery.recover(session, blocked, async () => 'second');

  release();
  await expect(second).resolves.toBe('second');
  expect(browsers.opens).toBe(2);
});

it.each(['unavailable', 'accepted', 'rechallenged'] as const)(
  'keeps automatic recovery private without a human display (%s)',
  async (outcome) => {
    const session = await new SessionManager(new InMemorySessionStore()).open(
      { sourceId: 'test.no-display', accountId: 'default', networkKey: 'direct' },
      { identity: { userAgent: 'Test/1', policy: 'allow-joint-update' } },
    );
    const browser = Object.assign(new ControlledBrowsers(), { humanAvailable: false });
    let solverCalled = false;
    const recovery = new StandaloneRecovery(
      browser,
      new AutomaticRecovery({
        async solve() {
          solverCalled = true;

          if (outcome === 'unavailable') {
            throw new SourceError('CHALLENGE_SOLVER_UNAVAILABLE', 'No automatic solver');
          }

          return { generation: session.generation, userAgent: 'Test/1', networkKey: 'direct', cookies: [], challenge: true };
        },
      }),
    );
    const events: InterventionSnapshot[] = [];

    recovery.subscribe((snapshot) => events.push(snapshot));
    const replay = async () => {
      if (outcome === 'rechallenged') {
        throw new SourceError('CHALLENGE', 'Still challenged', { status: 403 });
      }

      return 'pages';
    };
    const result = recovery.recover(session, blocked, replay);

    if (outcome === 'accepted') {
      await expect(result).resolves.toBe('pages');
    } else if (outcome === 'rechallenged') {
      await expect(result).rejects.toMatchObject({ code: 'CHALLENGE_REPLAY_BLOCKED', details: { status: 403 } });
    } else {
      await expect(result).rejects.toMatchObject({ code: 'BROWSER_UNAVAILABLE' });
    }

    expect(solverCalled).toBe(true);
    expect(events).toEqual([]);
    expect(recovery.snapshot()).toEqual([]);
    expect(browser.opens).toBe(0);
    await recovery.close();
  },
);

describe('correlated shared interventions', () => {
  it('shares one intervention/browser across blocked pages and cancels only the requested operation', async () => {
    const session = await sessionFor(new SessionManager(new InMemorySessionStore()), 'test.pages');
    const browser = new ControlledBrowsers();
    const recovery = new StandaloneRecovery(browser, undefined, {
      pollIntervalMs: 5,
      timeoutMs: 1000,
    });
    let ready = false;
    const cancel = new AbortController();
    const operation = (id: string) => async () => {
      if (!ready) {
        throw blocked;
      }

      return { id };
    };
    const first = recovery.recover(session, blocked, operation('one'), {
      operationId: 'page-one',
      signal: cancel.signal,
    });
    const firstRejected = expect(first).rejects.toMatchObject({ name: 'AbortError' });
    const second = recovery.recover(session, blocked, operation('two'), {
      operationId: 'page-two',
    });
    const third = recovery.recover(session, blocked, operation('three'), {
      operationId: 'page-three',
    });

    await expect.poll(() => recovery.snapshot()[0]?.state).toBe('WAITING_FOR_HUMAN');
    expect(recovery.snapshot()).toHaveLength(1);
    expect(recovery.snapshot()[0]?.operationIds).toEqual(['page-one', 'page-two', 'page-three']);
    cancel.abort();
    await firstRejected;
    ready = true;
    expect(await Promise.all([second, third])).toEqual([{ id: 'two' }, { id: 'three' }]);
    await recovery.close();
    expect(browser.opens).toBe(1);
    expect(browser.active).toBe(0);
    expect(recovery.snapshot()[0]?.state).toBe('RESOLVED');
  });

  it('queues other sessions while the single interactive browser slot is occupied', async () => {
    const manager = new SessionManager(new InMemorySessionStore());
    const one = await sessionFor(manager, 'test.one');
    const two = await sessionFor(manager, 'test.two');
    const browser = new ControlledBrowsers();
    const recovery = new StandaloneRecovery(browser, undefined, {
      pollIntervalMs: 5,
      timeoutMs: 2000,
    });
    let firstReady = false;
    let secondReady = false;
    const first = recovery.recover(one, blocked, async () => {
      if (!firstReady) {
        throw blocked;
      }

      return 'one';
    });

    await expect.poll(() => recovery.snapshot()[0]?.state).toBe('WAITING_FOR_HUMAN');
    const second = recovery.recover(two, blocked, async () => {
      if (!secondReady) {
        throw blocked;
      }

      return 'two';
    });

    await expect.poll(() => recovery.snapshot().find((item) => item.sessionId === two.id)?.state).toBe('AUTO_SOLVING');
    expect(browser.opens).toBe(1);
    firstReady = true;
    expect(await first).toBe('one');
    await expect.poll(() => recovery.snapshot().find((item) => item.sessionId === two.id)?.state).toBe('WAITING_FOR_HUMAN');
    secondReady = true;
    expect(await second).toBe('two');
    await recovery.close();
    expect(browser.peak).toBe(1);
    expect(browser.active).toBe(0);
  });

  it('makes browser loss observable and never reports that session ready', async () => {
    const session = await sessionFor(new SessionManager(new InMemorySessionStore()), 'test.loss');
    const browser = new ControlledBrowsers();
    const recovery = new StandaloneRecovery(browser, undefined, {
      pollIntervalMs: 5,
      timeoutMs: 1000,
    });
    const states: string[] = [];

    recovery.subscribe((event) => states.push(event.state));
    const pending = recovery.recover(session, blocked, async () => {
      throw blocked;
    });
    const rejected = expect(pending).rejects.toMatchObject({ code: 'BROWSER_LOST' });

    await expect.poll(() => recovery.snapshot()[0]?.state).toBe('WAITING_FOR_HUMAN');
    browser.lose(session.id);
    await rejected;
    await recovery.close();
    expect(session.status).toBe('BROWSER_LOST');
    expect(recovery.snapshot()[0]?.state).toBe('BROWSER_LOST');
    expect(states).not.toContain('RESOLVED');
    expect(JSON.stringify(recovery.snapshot())).not.toMatch(/cookies|userAgent|cdpEndpoint|chrome\.exe/i);
  });

  it('keeps the intervention when its address fails to open as a page and opens the site root instead', async () => {
    const session = await sessionFor(new SessionManager(new InMemorySessionStore()), 'test.api');
    const visited: string[] = [];
    const browser = new (class extends ControlledBrowsers {
      override async open(opened: RuntimeSession): Promise<RuntimeBrowser> {
        const handle = await super.open(opened);

        handle.page.goto = async (url: string) => {
          visited.push(url);

          // An API address answers an error status to a navigation (net::ERR_HTTP_RESPONSE_CODE_FAILURE).
          if (url !== 'https://source.test/') {
            throw new SourceError('INTERVENTION_REQUIRED', 'Solver bridge failed', { reason: 'INTERNAL_ERROR' });
          }
        };

        return handle;
      }
    })();
    const recovery = new StandaloneRecovery(browser, undefined, { pollIntervalMs: 5, timeoutMs: 1000 });
    let ready = false;
    const pending = recovery.recover(
      session,
      blocked,
      async () => {
        if (!ready) {
          throw blocked;
        }

        return 'listed';
      },
      { operationId: 'search' },
    );

    await expect.poll(() => recovery.snapshot()[0]?.browserAvailable).toBe(true);
    expect(visited).toEqual(['https://source.test/api', 'https://source.test/']);
    expect(recovery.snapshot()[0]?.state).toMatch(/^(WAITING_FOR_HUMAN|VALIDATING)$/);
    expect(recovery.snapshot()[0]?.browserAvailable).toBe(true);
    ready = true;
    expect(await pending).toBe('listed');
    expect(recovery.snapshot()[0]?.state).toBe('RESOLVED');
    await recovery.close();
  });

  it('reports an operation as waiting for a person only during the human phase', async () => {
    const session = await sessionFor(new SessionManager(new InMemorySessionStore()), 'test.human');
    const browser = new ControlledBrowsers();
    const recovery = new StandaloneRecovery(browser, undefined, {
      pollIntervalMs: 5,
      timeoutMs: 150,
    });
    const pending = recovery.recover(
      session,
      blocked,
      async () => {
        throw blocked;
      },
      { operationId: 'search' },
    );
    const expired = expect(pending).rejects.toMatchObject({ code: 'INTERVENTION_EXPIRED' });

    // The automatic phase comes first; its waits keep following the operation's deadline.
    expect(recovery.waitingForHuman('search')).toBe(false);
    await expect.poll(() => recovery.waitingForHuman('search')).toBe(true);
    expect(recovery.snapshot()[0]?.state).toMatch(/^(WAITING_FOR_HUMAN|VALIDATING)$/);
    expect(recovery.waitingForHuman('another')).toBe(false);
    await expired;
    expect(recovery.waitingForHuman('search')).toBe(false);
    await recovery.close();
  });

  it('expires bounded waits and permits explicit cancellation by intervention ID', async () => {
    const session = await sessionFor(new SessionManager(new InMemorySessionStore()), 'test.timeout');
    const browser = new ControlledBrowsers();
    const recovery = new StandaloneRecovery(browser, undefined, {
      pollIntervalMs: 5,
      timeoutMs: 80,
    });

    await expect(
      recovery.recover(session, blocked, async () => {
        throw blocked;
      }),
    ).rejects.toMatchObject({ code: 'INTERVENTION_EXPIRED' });
    expect(recovery.snapshot()[0]?.state).toBe('EXPIRED');
    const later = recovery.recover(session, blocked, async () => {
      throw blocked;
    });
    const rejected = expect(later).rejects.toMatchObject({ code: 'CANCELLED' });

    await expect.poll(() => recovery.snapshot().filter((item) => item.state === 'WAITING_FOR_HUMAN').length).toBe(1);
    const id = recovery.snapshot().find((item) => item.state === 'WAITING_FOR_HUMAN')!.id;

    expect(recovery.cancel(id)).toBe(true);
    await rejected;
    await recovery.close();
    expect(browser.active).toBe(0);
  });
});

/** A clock whose time the test moves; sleeping still yields to timers so validations keep polling. */
class TestClock implements Clock {
  current = 1_000_000;

  now(): number {
    return this.current;
  }

  async sleep(milliseconds: number, signal?: AbortSignal): Promise<void> {
    signal?.throwIfAborted();
    await new Promise<void>((resolve, reject) => {
      const timer = setTimeout(resolve, Math.min(milliseconds, 5));

      signal?.addEventListener(
        'abort',
        () => {
          clearTimeout(timer);
          reject(signal.reason);
        },
        { once: true },
      );
    });
  }
}

const challenged = async () => {
  throw blocked;
};
const ended = (recovery: StandaloneRecovery) =>
  recovery.snapshot().map(({ state, endReason }: InterventionSnapshot) => ({ state, endReason }));

describe('verification end reasons', () => {
  it('names a resolution, an expiry, an explicit cancellation and a context that closed', async () => {
    const manager = new SessionManager(new InMemorySessionStore());
    const recovery = new StandaloneRecovery(new ControlledBrowsers(), undefined, { pollIntervalMs: 5, timeoutMs: 2000 });
    let ready = false;
    const resolved = recovery.recover(await sessionFor(manager, 'test.resolved'), blocked, async () => {
      if (!ready) {
        throw blocked;
      }

      return 'ok';
    });

    await expect.poll(() => recovery.snapshot()[0]?.state).toBe('WAITING_FOR_HUMAN');
    ready = true;
    expect(await resolved).toBe('ok');
    expect(ended(recovery)).toEqual([{ state: 'RESOLVED', endReason: 'RESOLVED' }]);

    const cancelled = recovery.recover(await sessionFor(manager, 'test.cancelled'), blocked, challenged);
    const cancelledRejected = expect(cancelled).rejects.toMatchObject({ code: 'CANCELLED' });

    await expect.poll(() => recovery.snapshot().find((item) => item.state === 'WAITING_FOR_HUMAN')).toBeDefined();
    recovery.cancel(recovery.snapshot().find((item) => item.state === 'WAITING_FOR_HUMAN')!.id);
    await cancelledRejected;
    expect(ended(recovery).at(-1)).toEqual({ state: 'CANCELLED', endReason: 'CANCELLED' });

    const stopped = recovery.recover(await sessionFor(manager, 'test.stopped'), blocked, challenged);
    const stoppedRejected = expect(stopped).rejects.toMatchObject({ code: 'CANCELLED' });

    await expect.poll(() => recovery.snapshot().find((item) => item.state === 'WAITING_FOR_HUMAN')).toBeDefined();
    await recovery.close();
    await stoppedRejected;
    expect(ended(recovery).at(-1)).toEqual({ state: 'CANCELLED', endReason: 'RUNNER_STOPPED' });

    const expiring = new StandaloneRecovery(new ControlledBrowsers(), undefined, { pollIntervalMs: 5, timeoutMs: 80 });

    await expect(expiring.recover(await sessionFor(manager, 'test.expired'), blocked, challenged)).rejects.toMatchObject({
      code: 'INTERVENTION_EXPIRED',
    });
    expect(ended(expiring)).toEqual([{ state: 'EXPIRED', endReason: 'EXPIRED' }]);
    await expiring.close();
  });

  it('ends a verification nobody waits for any more as no longer needed', async () => {
    const session = await sessionFor(new SessionManager(new InMemorySessionStore()), 'test.left');
    const recovery = new StandaloneRecovery(new ControlledBrowsers(), undefined, { pollIntervalMs: 5, timeoutMs: 1000 });
    const leave = new AbortController();
    const pending = recovery.recover(session, blocked, challenged, { operationId: 'search', signal: leave.signal });
    const rejected = expect(pending).rejects.toMatchObject({ name: 'AbortError' });

    await expect.poll(() => recovery.snapshot()[0]?.state).toBe('WAITING_FOR_HUMAN');
    leave.abort();
    await rejected;
    await expect.poll(() => ended(recovery)).toEqual([{ state: 'CANCELLED', endReason: 'NO_LONGER_NEEDED' }]);
    await recovery.close();
  });

  it('reports a lost browser and a browser that cannot open the site, never as cancelled', async () => {
    const manager = new SessionManager(new InMemorySessionStore());
    const lostSession = await sessionFor(manager, 'test.lost');
    const browsers = new ControlledBrowsers();
    const recovery = new StandaloneRecovery(browsers, undefined, { pollIntervalMs: 5, timeoutMs: 1000 });
    const lost = recovery.recover(lostSession, blocked, challenged);
    const lostRejected = expect(lost).rejects.toMatchObject({ code: 'BROWSER_LOST' });

    await expect.poll(() => recovery.snapshot()[0]?.state).toBe('WAITING_FOR_HUMAN');
    browsers.lose(lostSession.id);
    await lostRejected;
    expect(ended(recovery)).toEqual([{ state: 'BROWSER_LOST', endReason: 'BROWSER_LOST' }]);
    await recovery.close();

    const unreachable = await sessionFor(manager, 'test.unreachable');
    const failing = new (class extends ControlledBrowsers {
      override async open(opened: RuntimeSession): Promise<RuntimeBrowser> {
        const handle = await super.open(opened);

        handle.page.goto = async () => {
          throw new SourceError('INTERVENTION_REQUIRED', 'Solver bridge failed', { reason: 'INTERNAL_ERROR' });
        };

        return handle;
      }
    })();
    const navigation = new StandaloneRecovery(failing, undefined, { pollIntervalMs: 5, timeoutMs: 1000 });

    await expect(navigation.recover(unreachable, blocked, challenged)).rejects.toMatchObject({ code: 'BROWSER_FAILED' });
    expect(ended(navigation)).toEqual([{ state: 'CANCELLED', endReason: 'BROWSER_FAILED' }]);
    expect(failing.active).toBe(0);
    await navigation.close();

    const broken = new (class extends ControlledBrowsers {
      override async open(): Promise<RuntimeBrowser> {
        throw new Error('Chromium could not start');
      }
    })();
    const opening = new StandaloneRecovery(broken, undefined, { pollIntervalMs: 5, timeoutMs: 1000 });

    await expect(opening.recover(await sessionFor(manager, 'test.broken'), blocked, challenged)).rejects.toMatchObject({
      code: 'BROWSER_FAILED',
    });
    expect(ended(opening)).toEqual([{ state: 'CANCELLED', endReason: 'BROWSER_FAILED' }]);
    await opening.close();
  });
});

describe('a site that blocks the server', () => {
  it('ends the verification before its deadline when the browser shows no challenge and validations stay challenged', async () => {
    const session = await sessionFor(new SessionManager(new InMemorySessionStore()), 'test.blocked');
    const browser = new ControlledBrowsers();
    const clock = new TestClock();
    const recovery = new StandaloneRecovery(browser, undefined, { pollIntervalMs: 5, timeoutMs: 60000, clock });
    let validations = 0;

    const snapshots: InterventionSnapshot[] = [];

    recovery.subscribe((snapshot) => snapshots.push(snapshot));
    browser.challengeShown = false;
    await expect(
      recovery.recover(session, blocked, async () => {
        validations++;

        throw blocked;
      }),
    ).rejects.toMatchObject({ code: 'SERVER_BLOCKED', details: { pausedUntil: clock.current + 20 * 60 * 1000 } });
    expect(validations).toBe(3);
    expect(snapshots.some((snapshot) => snapshot.browserAvailable || snapshot.state.startsWith('WAITING_FOR_'))).toBe(false);
    expect(ended(recovery)).toEqual([{ state: 'CANCELLED', endReason: 'SERVER_BLOCKED' }]);
    expect(browser.active).toBe(0);
    await recovery.close();
  });

  it('checks the other IP families before it counts the server as blocked', async () => {
    const manager = new SessionManager(new InMemorySessionStore());
    const browser = new ControlledBrowsers();
    const recovery = new StandaloneRecovery(browser, undefined, {
      pollIntervalMs: 5,
      timeoutMs: 60000,
      clock: new TestClock(),
      addressFamilies: () => [4, 6],
    });
    const replay = (session: RuntimeSession, accepted?: number) => {
      const families: (number | undefined)[] = [];

      return {
        families,
        run: async () => {
          families.push(session.addressFamily);

          if (session.addressFamily !== accepted) {
            throw blocked;
          }

          return 'pages';
        },
      };
    };

    browser.challengeShown = false;
    const solved = await sessionFor(manager, 'test.other-family');
    const accepted = replay(solved, 6);

    await expect(recovery.recover(solved, blocked, accepted.run)).resolves.toBe('pages');
    expect(accepted.families).toEqual([undefined, 4, 6]);
    expect(solved.addressFamily).toBe(6);

    const refused = await sessionFor(manager, 'test.no-family');
    const rejected = replay(refused, 0);

    await expect(recovery.recover(refused, blocked, rejected.run)).rejects.toMatchObject({ code: 'SERVER_BLOCKED' });
    expect(rejected.families).toEqual([undefined, 4, 6]);
    expect(refused.addressFamily).toBeUndefined();
    await recovery.close();
  });

  it('returns a failed replay to its own waiter and still checks a second operation for a challenge', async () => {
    const session = await sessionFor(new SessionManager(new InMemorySessionStore()), 'test.shared-failure');
    const recovery = new StandaloneRecovery(new ControlledBrowsers(), undefined, { pollIntervalMs: 5, timeoutMs: 1000 });
    const failure = new SourceError('HTTP_ERROR', 'Source is unavailable', { status: 503 });
    const first = recovery.recover(
      session,
      blocked,
      async () => {
        throw failure;
      },
      { operationId: 'first' },
    );
    const second = recovery.recover(session, blocked, challenged, { operationId: 'second' });
    const cancelled = expect(second).rejects.toMatchObject({ code: 'CANCELLED' });

    await expect(first).rejects.toBe(failure);
    await expect.poll(() => recovery.waitingForHuman('second')).toBe(true);
    expect(recovery.waitingForHuman('first')).toBe(false);
    expect(recovery.snapshot()[0]?.operationIds).toEqual(['second']);
    await recovery.close();
    await cancelled;
  });

  it('stops retrying a reader verification when its replay returns an ordinary HTTP error', async () => {
    const session = await sessionFor(new SessionManager(new InMemorySessionStore()), 'test.reader-replay');
    const recovery = new StandaloneRecovery(new ControlledBrowsers(), undefined, { pollIntervalMs: 5, timeoutMs: 1000 });
    const verification = new SourceError('READER_VERIFICATION_REQUIRED', 'Reader needs verification', {
      url: 'https://source.test/reader',
    });
    const forbidden = new SourceError('HTTP_ERROR', 'Access denied', { status: 403 });
    let attempts = 0;

    await expect(
      recovery.recover(session, verification, async () => {
        attempts++;

        throw forbidden;
      }),
    ).rejects.toBe(forbidden);
    expect(attempts).toBe(1);
    await recovery.close();
  });

  it('lets a reader collector share the browser after a failed HTTP replay', async () => {
    const session = await sessionFor(new SessionManager(new InMemorySessionStore()), 'test.shared-reader');
    const browser = new ControlledBrowsers();
    const recovery = new StandaloneRecovery(browser, undefined, { pollIntervalMs: 5, timeoutMs: 1000 });
    const failure = new SourceError('HTTP_ERROR', 'Source is unavailable', { status: 503 });

    browser.challengeShown = false;
    const first = recovery.recover(session, blocked, async () => {
      throw failure;
    });
    const second = recovery.collect(session, {
      url: 'https://source.test/reader',
      origin: 'https://source.test',
      operationId: 'collector',
      reference: {},
      reason: 'Reader verification',
      timeoutMs: 1000,
      async collect() {
        expect(recovery.waitingForHuman('collector')).toBe(true);

        return 'reader data';
      },
      validate: (value) => value === 'reader data',
    });

    await expect(first).rejects.toBe(failure);
    await expect(second).resolves.toBe('reader data');
    expect(browser.opens).toBe(1);
    await recovery.close();
  });

  it.each(['HTTP_ERROR', 'INVALID_RESPONSE', 'INVALID_IMAGE'] as const)('ends recovery with the replay error %s', async (code) => {
    const session = await sessionFor(new SessionManager(new InMemorySessionStore()), 'test.failed-replay');
    const recovery = new StandaloneRecovery(new ControlledBrowsers(), undefined, { pollIntervalMs: 5, timeoutMs: 1000 });
    const snapshots: InterventionSnapshot[] = [];
    const failure = new SourceError(code, 'Ordinary source failure', { status: 503 });

    recovery.subscribe((snapshot) => snapshots.push(snapshot));
    await expect(
      recovery.recover(session, blocked, async () => {
        throw failure;
      }),
    ).rejects.toBe(failure);
    expect(snapshots.some((snapshot) => snapshot.browserAvailable || snapshot.state.startsWith('WAITING_FOR_'))).toBe(false);
    expect(recovery.snapshot()[0]).toMatchObject({ endReason: 'NO_LONGER_NEEDED', lastError: code });
    await recovery.close();
  });

  it('keeps the verification for a person while the page shows a challenge', async () => {
    const session = await sessionFor(new SessionManager(new InMemorySessionStore()), 'test.challenge');
    const recovery = new StandaloneRecovery(new ControlledBrowsers(), undefined, { pollIntervalMs: 5, timeoutMs: 150 });

    await expect(recovery.recover(session, blocked, challenged)).rejects.toMatchObject({ code: 'INTERVENTION_EXPIRED' });
    expect(ended(recovery)).toEqual([{ state: 'EXPIRED', endReason: 'EXPIRED' }]);
    await recovery.close();
  });

  it('pauses verifications of that session for 20 minutes of the same identity', async () => {
    const manager = new SessionManager(new InMemorySessionStore());
    const session = await sessionFor(manager, 'test.pause');
    const browser = new ControlledBrowsers();
    const clock = new TestClock();
    const recovery = new StandaloneRecovery(browser, undefined, { pollIntervalMs: 5, timeoutMs: 60000, clock });

    browser.challengeShown = false;
    await expect(recovery.recover(session, blocked, challenged)).rejects.toMatchObject({ code: 'SERVER_BLOCKED' });
    const pausedUntil = clock.current + 20 * 60 * 1000;

    // Ten minutes later the same search fails at once, opening no verification or browser.
    clock.current += 10 * 60 * 1000;
    await expect(recovery.recover(session, blocked, challenged, { operationId: 'again' })).rejects.toMatchObject({
      code: 'SERVER_BLOCKED',
      details: { pausedUntil },
    });
    expect(recovery.snapshot().filter((item) => item.state !== 'CANCELLED')).toEqual([]);
    expect(browser.opens).toBe(1);

    // Another proxy or User-Agent is another generation: the pause no longer applies.
    browser.challengeShown = true;
    await session.updateIdentity({ ...session.identity, proxy: 'http://proxy.test:8080' });
    const proxied = expect(recovery.recover(session, blocked, challenged, { operationId: 'proxied' })).rejects.toMatchObject({
      code: 'CANCELLED',
    });

    await expect.poll(() => recovery.snapshot().filter((item) => item.state === 'WAITING_FOR_HUMAN')).toHaveLength(1);
    await recovery.close(session.id, 'CANCELLED');
    await proxied;
    await session.updateIdentity({ userAgent: 'Other/2', policy: 'fixed' });
    const renewed = recovery.recover(session, blocked, challenged, { operationId: 'renewed' });
    const renewedRejected = expect(renewed).rejects.toMatchObject({ code: 'CANCELLED' });

    await expect.poll(() => recovery.snapshot().filter((item) => item.state === 'WAITING_FOR_HUMAN')).toHaveLength(1);
    await recovery.close(session.id, 'CANCELLED');
    await renewedRejected;

    // After 20 minutes the recovery follows its normal course again.
    const other = await sessionFor(manager, 'test.pause-end');

    browser.challengeShown = false;
    await expect(recovery.recover(other, blocked, challenged)).rejects.toMatchObject({ code: 'SERVER_BLOCKED' });
    clock.current += 20 * 60 * 1000 + 1;
    browser.challengeShown = true;
    const later = recovery.recover(other, blocked, challenged, { operationId: 'later' });
    const laterRejected = expect(later).rejects.toMatchObject({ code: 'CANCELLED' });

    await expect.poll(() => recovery.snapshot().filter((item) => item.state === 'WAITING_FOR_HUMAN')).toHaveLength(1);
    await recovery.close();
    await laterRejected;
  });
});
