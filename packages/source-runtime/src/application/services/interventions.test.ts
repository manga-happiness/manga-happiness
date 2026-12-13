import { describe, expect, it } from 'vitest';
import { SourceError } from '@manga-happiness/extractor-sdk';
import { PlaywrightBrowserController, SessionManager, StandaloneRecovery, InMemorySessionStore } from '../../index.js';
import type { RuntimeBrowser, RuntimeSession } from '../../index.js';

class ControlledBrowsers extends PlaywrightBrowserController {
  opens = 0;
  active = 0;
  peak = 0;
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

    await expect.poll(() => recovery.snapshot().find((item) => item.sessionId === two.id)?.state).toBe('WAITING_FOR_BROWSER');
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

    await expect.poll(() => visited).toEqual(['https://source.test/api', 'https://source.test/']);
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
