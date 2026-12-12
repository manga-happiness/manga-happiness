import { describe, expect, it } from 'vitest';
import type { Clock } from '../../application/ports/clock.js';
import { RequestGate } from './request-gate.js';

type Priority = 'interactive' | 'background';

/** A clock whose sleeps end only when the test advances it, or at once when `instant`. */
class TestClock implements Clock {
  time = 0;
  private sleepers: Array<{ at: number; wake: () => void }> = [];

  constructor(private readonly instant = false) {}

  now(): number {
    return this.time;
  }

  sleep(milliseconds: number): Promise<void> {
    if (this.instant) {
      this.time += milliseconds;

      return Promise.resolve();
    }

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

/** Records the order in which requests get through the gate and keeps their releases by name. */
function recorder(gate: RequestGate) {
  const order: string[] = [];
  const releases = new Map<string, () => void>();
  const request = (name: string, priority?: Priority, signal = new AbortController().signal) =>
    gate.acquire(signal, priority).then((release) => {
      order.push(name);
      releases.set(name, release);
    });
  const release = async (name: string) => {
    releases.get(name)!();
    await settle();
  };

  return { order, request, release };
}

describe('request gate priority', () => {
  it('lets interactive requests alone use every slot', async () => {
    const gate = recorder(new RequestGate(4, 1000, new TestClock(true)));

    ['a', 'b', 'c', 'd', 'e'].forEach((name) => void gate.request(name, 'interactive'));
    await settle();

    expect(gate.order).toEqual(['a', 'b', 'c', 'd']);
  });

  it('keeps one background request in flight while interactive requests go first', async () => {
    const gate = recorder(new RequestGate(2, 1000, new TestClock(true)));

    void gate.request('read 1', 'interactive');
    void gate.request('read 2', 'interactive');
    await settle();
    void gate.request('download 1', 'background');
    void gate.request('download 2', 'background');
    void gate.request('read 3', 'interactive');
    void gate.request('read 4', 'interactive');
    await settle();

    // No background request in flight: the first freed slot goes to it.
    await gate.release('read 1');
    expect(gate.order.slice(2)).toEqual(['download 1']);

    // One already in flight: the next slots go to reading.
    await gate.release('read 2');
    await gate.release('read 3');
    expect(gate.order.slice(2)).toEqual(['download 1', 'read 3', 'read 4']);

    // The background request that finishes passes its slot to the next one.
    await gate.release('download 1');
    expect(gate.order.slice(2)).toEqual(['download 1', 'read 3', 'read 4', 'download 2']);
  });

  it('alternates the classes on a single slot', async () => {
    const gate = recorder(new RequestGate(1, 1000, new TestClock(true)));

    void gate.request('read 1', 'interactive');
    await settle();
    void gate.request('read 2', 'interactive');
    void gate.request('read 3', 'interactive');
    void gate.request('download 1', 'background');
    void gate.request('download 2', 'background');
    await settle();

    for (const name of ['read 1', 'download 1', 'read 2', 'download 2']) {
      await gate.release(name);
    }

    expect(gate.order).toEqual(['read 1', 'download 1', 'read 2', 'download 2', 'read 3']);
  });

  it('gives background a start turn after at most three interactive ones', async () => {
    const clock = new TestClock();
    const gate = recorder(new RequestGate(Number.MAX_SAFE_INTEGER, 1, clock));

    void gate.request('first', 'background');
    await settle();
    ['read 1', 'read 2', 'read 3', 'read 4', 'read 5'].forEach((name) => void gate.request(name, 'interactive'));
    ['download 1', 'download 2', 'download 3'].forEach((name) => void gate.request(name, 'background'));
    await settle();
    expect(gate.order).toEqual(['first']);

    for (let turn = 0; turn < 8; turn++) {
      await clock.advance(1000);
    }

    expect(gate.order).toEqual(['first', 'read 1', 'read 2', 'read 3', 'download 1', 'read 4', 'read 5', 'download 2', 'download 3']);
  });

  it('serves requests without a class in arrival order', async () => {
    const gate = recorder(new RequestGate(1, 1000, new TestClock(true)));

    void gate.request('a');
    await settle();
    ['b', 'c', 'd'].forEach((name) => void gate.request(name));
    await settle();

    for (const name of ['a', 'b', 'c']) {
      await gate.release(name);
    }

    expect(gate.order).toEqual(['a', 'b', 'c', 'd']);
  });

  it.each(['interactive', 'background'] as const)('removes a cancelled %s wait for a slot from its queue', async (priority) => {
    const gate = recorder(new RequestGate(1, 1000, new TestClock(true)));
    const cancel = new AbortController();

    void gate.request('holder', priority);
    await settle();
    const cancelled = gate.request('cancelled', priority, cancel.signal);

    void gate.request('next', priority);
    await settle();
    cancel.abort();
    await expect(cancelled).rejects.toBeDefined();
    await gate.release('holder');

    expect(gate.order).toEqual(['holder', 'next']);
  });

  it.each(['interactive', 'background'] as const)('returns the slot of a %s request cancelled while waiting to start', async (priority) => {
    const clock = new TestClock();
    const gate = recorder(new RequestGate(1, 1, clock));
    const cancel = new AbortController();

    void gate.request('first', priority);
    await settle();
    await gate.release('first');
    const cancelled = gate.request('cancelled', priority, cancel.signal);

    await settle();
    cancel.abort();
    await expect(cancelled).rejects.toBeDefined();
    void gate.request('next', priority === 'interactive' ? 'background' : 'interactive');
    await clock.advance(1000);

    expect(gate.order).toEqual(['first', 'next']);
  });
});
