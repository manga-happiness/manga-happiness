import { describe, expect, it } from 'vitest';
import { SolverQueue } from './solver-queue.js';
import type { SolverWaitClass } from './solver-wait-class.js';

const ticket = (priority: SolverWaitClass, signal?: AbortSignal) => ({
  priority: () => priority,
  ...(signal ? { signal } : {}),
});
const flush = () => new Promise((resolve) => setImmediate(resolve));

/** Records the order in which acquisitions are granted. */
function track(queue: SolverQueue, name: string, priority: SolverWaitClass, signal?: AbortSignal) {
  const state: { name: string; release?: () => void; error?: unknown } = { name };
  const promise = queue.acquire(ticket(priority, signal)).then(
    (release) => {
      state.release = release;
      order.push(name);
    },
    (error: unknown) => {
      state.error = error;
    },
  );

  return Object.assign(state, { promise });
}

let order: string[] = [];

describe('SolverQueue', () => {
  it('serializes resolutions with the default limit of one', async () => {
    order = [];
    const queue = new SolverQueue();
    const first = track(queue, 'a', 'background');
    const second = track(queue, 'b', 'background');

    await flush();
    expect(order).toEqual(['a']);
    expect(queue.running).toBe(1);
    expect(queue.waiting).toBe(1);
    first.release!();
    await flush();
    expect(order).toEqual(['a', 'b']);
    second.release!();
    expect(queue.running).toBe(0);
    expect(queue.configured).toBe(false);
  });

  it('runs up to the limit in parallel', async () => {
    order = [];
    const queue = new SolverQueue(3);
    const tickets = ['a', 'b', 'c', 'd'].map((name) => track(queue, name, 'background'));

    await flush();
    expect(order).toEqual(['a', 'b', 'c']);
    tickets[1]!.release!();
    await flush();
    expect(order).toEqual(['a', 'b', 'c', 'd']);
  });

  it('serves interactive waits before background waits and keeps FIFO within a class', async () => {
    order = [];
    const queue = new SolverQueue();
    const running = track(queue, 'download-running', 'background');

    track(queue, 'download-1', 'background');
    track(queue, 'search-1', 'interactive');
    track(queue, 'download-2', 'background');
    track(queue, 'search-2', 'interactive');
    await flush();
    expect(order).toEqual(['download-running']);
    running.release!();
    await flush();
    expect(order.at(-1)).toBe('search-1');
  });

  it('serves the full priority order as slots free', async () => {
    order = [];
    const queue = new SolverQueue();
    const all = [
      track(queue, 'running', 'background'),
      track(queue, 'download-1', 'background'),
      track(queue, 'search-1', 'interactive'),
      track(queue, 'download-2', 'background'),
      track(queue, 'search-2', 'interactive'),
    ];

    for (let index = 0; index < all.length; index++) {
      await flush();
      all.find((entry) => entry.name === order.at(-1))!.release!();
    }

    await flush();
    expect(order).toEqual(['running', 'search-1', 'search-2', 'download-1', 'download-2']);
  });

  it('re-reads the priority of a waiting ticket when granting', async () => {
    order = [];
    const queue = new SolverQueue();
    const running = track(queue, 'running', 'background');

    track(queue, 'other', 'background');
    let promoted: SolverWaitClass = 'background';

    void queue.acquire({ priority: () => promoted }).then(() => order.push('promoted'));
    await flush();
    promoted = 'interactive';
    running.release!();
    await flush();
    expect(order).toEqual(['running', 'promoted']);
  });

  it('removes aborted waits without consuming a slot', async () => {
    order = [];
    const queue = new SolverQueue();
    const running = track(queue, 'running', 'interactive');
    const controller = new AbortController();
    const cancelled = track(queue, 'cancelled', 'interactive', controller.signal);

    track(queue, 'next', 'background');
    await flush();
    controller.abort(new Error('gone'));
    await cancelled.promise;
    expect(cancelled.error).toEqual(new Error('gone'));
    expect(queue.waiting).toBe(1);
    running.release!();
    await flush();
    expect(order).toEqual(['running', 'next']);
  });

  it('rejects a wait whose signal is already aborted', async () => {
    const queue = new SolverQueue();
    const controller = new AbortController();

    controller.abort(new Error('late'));
    await expect(queue.acquire(ticket('interactive', controller.signal))).rejects.toThrow('late');
  });

  it('applies a larger limit immediately and a smaller one without interrupting', async () => {
    order = [];
    const queue = new SolverQueue();
    const running = track(queue, 'a', 'background');

    track(queue, 'b', 'background');
    await flush();
    queue.setLimit(2);
    await flush();
    expect(order).toEqual(['a', 'b']);
    expect(queue.configured).toBe(true);

    const shrinking = new SolverQueue(3);

    order = [];
    const active = ['x', 'y', 'z'].map((name) => track(shrinking, name, 'background'));
    const waiting = track(shrinking, 'w', 'interactive');

    await flush();
    shrinking.setLimit(1);
    expect(shrinking.running).toBe(3);
    active[0]!.release!();
    active[1]!.release!();
    await flush();
    expect(waiting.release).toBeUndefined();
    active[2]!.release!();
    await flush();
    expect(order.at(-1)).toBe('w');
    running.release!();
  });

  it('ignores a repeated release', async () => {
    const queue = new SolverQueue(2);
    const release = await queue.acquire(ticket('background'));

    release();
    release();
    expect(queue.running).toBe(0);
  });

  it('rejects limits outside 1..8', () => {
    for (const limit of [0, 9, 1.5, -1]) {
      expect(() => new SolverQueue(limit)).toThrow(RangeError);
    }

    expect(() => new SolverQueue().setLimit(9)).toThrow(RangeError);
  });
});
