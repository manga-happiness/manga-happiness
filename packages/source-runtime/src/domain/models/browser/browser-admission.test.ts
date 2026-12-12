import { describe, expect, it } from 'vitest';
import { BrowserAdmission } from './browser-admission.js';

describe('shared human display admission', () => {
  it('queues independent contexts in FIFO order and cancelled waiters never consume capacity', async () => {
    const pool = new BrowserAdmission(1);
    const first = await pool.acquire(new AbortController().signal);
    const cancelled = new AbortController();
    const second = pool.acquire(cancelled.signal);
    const observed = second.catch((error) => error);
    let granted = false;
    const third = pool.acquire(new AbortController().signal).then((release) => {
      granted = true;

      return release;
    });

    await Promise.resolve();
    expect(granted).toBe(false);
    cancelled.abort(new Error('cancelled'));
    expect(await observed).toMatchObject({ message: 'cancelled' });
    first();
    first();
    const release = await third;

    expect(granted).toBe(true);
    release();
    const next = await pool.acquire(new AbortController().signal);

    next();
    const stopped = new AbortController();

    stopped.abort(new Error('stopped'));
    expect(() => pool.acquire(stopped.signal)).toThrow('stopped');
  });
});
