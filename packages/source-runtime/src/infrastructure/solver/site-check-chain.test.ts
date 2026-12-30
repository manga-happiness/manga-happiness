import { describe, expect, it } from 'vitest';
import { InMemorySessionStore, SessionManager, SolverQueue } from '../../index.js';
import { SiteCheckChain } from './site-check-chain.js';
import type { TrawlBrowser } from './trawl-browser.js';

const NOW = 1_800_000_000_000;

const session = () =>
  new SessionManager(new InMemorySessionStore()).open({ sourceId: 'test.checks', accountId: 'default', networkKey: 'direct' });

/** A trawl that opens a browser, or none when it is [offline]. */
function trawl(id: string, offline = false) {
  const asked: number[] = [];
  const closed: string[] = [];

  return {
    asked,
    closed,
    entry: {
      solver: { id, name: id },
      timeoutMs: 60000,
      client: {
        open: async (_session: unknown, { timeoutMs }: { timeoutMs: number }) => {
          asked.push(timeoutMs);

          if (offline) {
            throw new Error('offline');
          }

          return {
            userAgent: `${id}/1`,
            page: {},
            cookies: async () => [],
            onLost: () => () => {},
            close: async () => void closed.push(id),
          };
        },
      } as unknown as { open: () => Promise<TrawlBrowser> },
    },
  };
}

describe('standalone browsers for the checks of a site', () => {
  const opening = { url: 'https://source.test/', timeoutMs: 120000, exclude: [] as string[] };
  const interactive = { wait: 'interactive' as const, deadline: NOW + 90000 };

  it('opens the first solver left, sharing the deadline of whoever waits on screen', async () => {
    const [first, second] = [trawl('first', true), trawl('second')];
    const chain = new SiteCheckChain([first.entry, second.entry], new SolverQueue(), () => NOW);
    const { signal } = new AbortController();
    const target = await session();

    await expect(chain.open(target, { ...opening, wait: interactive }, signal)).rejects.toMatchObject({ solver: { id: 'first' } });
    expect(first.asked).toEqual([45000]);
    await expect(chain.open(target, { ...opening, wait: interactive, exclude: ['first'] }, signal)).resolves.toMatchObject({
      solver: { id: 'second' },
      browser: { userAgent: 'second/1' },
    });
    expect(second.asked).toEqual([60000]);
    await expect(chain.open(target, { ...opening, wait: interactive, exclude: ['first', 'second'] }, signal)).rejects.toMatchObject({
      solver: undefined,
    });
    expect(new SiteCheckChain([], new SolverQueue()).available).toBe(false);
  });

  it('holds its slot until the browser closes, and frees it when none opened', async () => {
    const [offline, open] = [trawl('offline', true), trawl('open')];
    const queue = new SolverQueue();
    const chain = new SiteCheckChain([offline.entry, open.entry], queue, () => NOW);
    const { signal } = new AbortController();
    const target = await session();
    const wait = { wait: 'background' as const };

    await expect(chain.open(target, { ...opening, wait }, signal)).rejects.toMatchObject({ solver: { id: 'offline' } });
    expect(queue.running).toBe(0);
    const { browser } = await chain.open(target, { ...opening, wait, exclude: ['offline'] }, signal);

    expect(queue.running).toBe(1);
    await browser.close();
    expect(queue.running).toBe(0);
    expect(open.closed).toEqual(['open']);
    await expect(
      chain.open(target, { ...opening, wait: { wait: 'interactive', deadline: NOW }, exclude: ['offline'] }, signal),
    ).rejects.toMatchObject({ code: 'CHALLENGE_SOLVER_TIMEOUT' });
    expect(queue.running).toBe(0);
  });
});
