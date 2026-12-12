import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ReaderVerification } from '../../../core/api/reader.models.js';
import { VerificationPolling, remainingMinutes } from './verification-polling.js';

const state = (value: string): ReaderVerification => ({ verificationId: 'v1', state: value, expiresAt: 120_000 });

describe('verification polling', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('reads every few seconds while visible and stops at a terminal state', async () => {
    const states = ['WAITING_FOR_HUMAN', 'AUTO_SOLVING', 'RESOLVED'];
    const read = vi.fn(async () => state(states.shift() ?? 'RESOLVED'));
    const seen: string[] = [];
    const polling = new VerificationPolling({ read, onChange: (value) => seen.push(value.state), visible: () => true, intervalMs: 1000 });

    polling.start('v1');

    for (let tick = 0; tick < 6; tick++) {
      await vi.advanceTimersByTimeAsync(1000);
    }

    expect(seen).toEqual(['WAITING_FOR_HUMAN', 'AUTO_SOLVING', 'RESOLVED']);
    expect(read).toHaveBeenCalledTimes(3);
  });

  it('pauses while the page is hidden and never retries after expiry', async () => {
    let visible = false;
    const read = vi.fn(async () => state('EXPIRED'));
    const polling = new VerificationPolling({ read, onChange: () => {}, visible: () => visible, intervalMs: 1000 });

    polling.start('v1');
    await vi.advanceTimersByTimeAsync(5000);
    expect(read).not.toHaveBeenCalled();
    visible = true;
    polling.wake();
    await vi.advanceTimersByTimeAsync(10_000);
    expect(read).toHaveBeenCalledTimes(1);
  });

  it('stops when the notice is removed', async () => {
    const read = vi.fn(async () => state('WAITING_FOR_HUMAN'));
    const polling = new VerificationPolling({ read, onChange: () => {}, visible: () => true, intervalMs: 1000 });

    polling.start('v1');
    await vi.advanceTimersByTimeAsync(1000);
    polling.stop();
    await vi.advanceTimersByTimeAsync(10_000);
    expect(read).toHaveBeenCalledTimes(1);
  });

  it('counts the remaining minutes', () => {
    expect(remainingMinutes(120_000, 0)).toBe(2);
    expect(remainingMinutes(61_000, 0)).toBe(2);
    expect(remainingMinutes(1_000, 5_000)).toBe(0);
    expect(remainingMinutes(null, 0)).toBeNull();
  });
});
