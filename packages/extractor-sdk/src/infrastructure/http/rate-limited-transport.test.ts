import { describe, expect, it } from 'vitest';
import type { Clock } from '../../application/ports/clock.js';
import type { HttpTransport } from '../../application/ports/http-transport.js';
import { RateLimitedTransport } from './rate-limited-transport.js';

/** A clock whose sleeps end only when the test advances it. */
class TestClock implements Clock {
  time = 0;
  private sleepers: Array<{ at: number; wake: () => void }> = [];

  now(): number {
    return this.time;
  }

  sleep(milliseconds: number): Promise<void> {
    return new Promise((wake) => this.sleepers.push({ at: this.time + milliseconds, wake }));
  }

  async advance(milliseconds: number): Promise<void> {
    this.time += milliseconds;
    const due = this.sleepers.filter((sleeper) => sleeper.at <= this.time);

    this.sleepers = this.sleepers.filter((sleeper) => sleeper.at > this.time);
    due.forEach((sleeper) => sleeper.wake());
    await settle();
  }
}

async function settle(): Promise<void> {
  for (let round = 0; round < 5; round++) {
    await new Promise((resolve) => setImmediate(resolve));
  }
}

function recording(): { calls: string[]; transport: HttpTransport } {
  const calls: string[] = [];

  return {
    calls,
    transport: {
      request: async (request) => {
        calls.push(new URL(request.url).pathname);

        return new Response('ok');
      },
    },
  };
}

describe('rate limited transport', () => {
  it('gives interactive requests the next start turns while a background one waits', async () => {
    const clock = new TestClock();
    const { calls, transport } = recording();
    const http = new RateLimitedTransport(transport, { requestsPerSecond: 1, clock });
    const pending = [http.request({ url: 'https://source.test/first', priority: 'background' })];

    await settle();
    pending.push(http.request({ url: 'https://source.test/download', priority: 'background' }));
    pending.push(http.request({ url: 'https://source.test/read', priority: 'interactive' }));
    await settle();
    await clock.advance(1000);
    await clock.advance(1000);
    await Promise.all(pending);

    expect(calls).toEqual(['/first', '/read', '/download']);
  });

  it('keeps arrival order for requests without a class', async () => {
    const clock = new TestClock();
    const { calls, transport } = recording();
    const http = new RateLimitedTransport(transport, { requestsPerSecond: 1, clock });
    const pending = ['/a', '/b', '/c'].map((path) => http.request({ url: `https://source.test${path}` }));

    await settle();
    await clock.advance(1000);
    await clock.advance(1000);
    await Promise.all(pending);

    expect(calls).toEqual(['/a', '/b', '/c']);
  });
});
