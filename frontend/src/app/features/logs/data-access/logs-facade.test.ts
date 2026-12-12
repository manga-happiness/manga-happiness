import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector, signal } from '@angular/core';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { LogsApi } from '../../../core/api/logs-api.js';
import type { LogFilter, LogPage, LogRecord } from '../../../core/api/logs.models.js';
import { logQuery } from '../../../core/api/logs.models.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { FILTER_DEBOUNCE_MS, LogsFacade, MAX_RECORDS, PAGE_SIZE } from './logs-facade.js';

type Cursors = { after?: string | null; before?: string | null; limit?: number };

const record = (sequence: number, message = `line ${sequence}`): LogRecord => ({
  id: `r${sequence}`,
  at: 1_700_000_000_000 + sequence,
  level: 'info',
  origin: 'backend',
  logger: 'test',
  message,
  context: {},
  tags: {},
  truncated: false,
});
const page = (records: LogRecord[], cursor: string, extra: Partial<LogPage> = {}): LogPage => ({
  records,
  cursor,
  olderCursor: records[0]?.id ?? null,
  hasOlder: false,
  ...extra,
});

let destroy: () => void;

beforeEach(() => vi.useFakeTimers());
afterEach(() => {
  destroy?.();
  destroy = () => {};
  vi.useRealTimers();
});

function setup(answer: (filter: LogFilter, cursors: Cursors) => Promise<LogPage>) {
  const listeners = new Set<() => void>();
  const calls: { filter: LogFilter; cursors: Cursors }[] = [];
  const api = {
    page: vi.fn((filter: LogFilter, cursors: Cursors) => {
      calls.push({ filter: structuredClone(filter), cursors: { ...cursors } });

      return answer(filter, cursors);
    }),
    exportUrl: (filter: LogFilter, after?: string | null) => `api/logs/export?${logQuery(filter, { after })}`,
  };
  const runtime = {
    connection: signal('connection.connected'),
    onLogsChange: (listener: () => void) => {
      listeners.add(listener);

      return () => listeners.delete(listener);
    },
  };
  const injector = Injector.create({
    providers: [LogsFacade, { provide: LogsApi, useValue: api }, { provide: RuntimeStatus, useValue: runtime }],
  });

  let destroyed = false;

  destroy = () => {
    if (!destroyed) {
      destroyed = true;
      injector.destroy();
    }
  };

  return { logs: injector.get(LogsFacade), api, calls, notify: () => listeners.forEach((listener) => listener()), listeners };
}

it('loads the newest records, follows notices from its cursor and orders by date both ways', async () => {
  let newest = 3;
  const f = setup(async (_filter, cursors) => {
    if (!cursors.after) {
      return page([record(1), record(2), record(3)], 'c3', { hasOlder: true });
    }

    const after = Number(cursors.after.slice(1));
    const fresh = Array.from({ length: newest - after }, (_, index) => record(after + index + 1));

    return page(fresh, `c${newest}`);
  });

  await f.logs.reload();
  expect(f.logs.state()).toBe('live');
  expect(f.logs.ordered().map((r) => r.id)).toEqual(['r3', 'r2', 'r1']);
  expect(f.logs.hasOlder()).toBe(true);

  newest = 5;
  f.notify();
  await vi.runAllTimersAsync();
  expect(f.calls.at(-1)?.cursors.after).toBe('c3');
  expect(f.logs.records().map((r) => r.id)).toEqual(['r1', 'r2', 'r3', 'r4', 'r5']);
  f.logs.setOrder('asc');
  expect(f.logs.ordered().map((r) => r.id)).toEqual(['r1', 'r2', 'r3', 'r4', 'r5']);
});

it('pauses without fetching and resumes from the stored cursor', async () => {
  let newest = 2;
  const f = setup(async (_filter, cursors) =>
    cursors.after ? page(newest > 2 ? [record(3), record(4)] : [], `c${newest}`) : page([record(1), record(2)], 'c2'),
  );

  await f.logs.reload();
  f.logs.pause();
  expect(f.logs.state()).toBe('paused');
  newest = 4;
  f.notify();
  await vi.runAllTimersAsync();
  expect(f.calls).toHaveLength(1);

  f.logs.resume();
  await vi.runAllTimersAsync();
  expect(f.logs.state()).toBe('live');
  expect(f.calls.at(-1)?.cursors.after).toBe('c2');
  expect(f.logs.records().map((r) => r.id)).toEqual(['r1', 'r2', 'r3', 'r4']);
});

it('debounces typed filters, reloads on the server and drops late answers of an older visit', async () => {
  const slow = Promise.withResolvers<LogPage>();
  let first = true;
  const f = setup(async (filter) => {
    if (filter.text === 'first' && first) {
      first = false;

      return slow.promise;
    }

    return page([record(9, filter.text)], 'c9');
  });

  await f.logs.reload();
  f.logs.setText('first');
  await vi.advanceTimersByTimeAsync(FILTER_DEBOUNCE_MS - 1);
  expect(f.calls).toHaveLength(1);
  await vi.advanceTimersByTimeAsync(1);
  expect(f.calls.at(-1)?.filter.text).toBe('first');

  f.logs.setLevels(['error']);
  await vi.runAllTimersAsync();
  slow.resolve(page([record(1, 'stale')], 'c1'));
  await vi.runAllTimersAsync();
  expect(f.calls.at(-1)?.filter).toMatchObject({ text: 'first', levels: ['error'] });
  expect(f.logs.records().map((r) => r.message)).toEqual(['first']);
});

it('keeps at most the record limit and lets older pages fill back from the first one shown', async () => {
  let call = 0;
  const f = setup(async (_filter, cursors) => {
    call++;

    if (cursors.before) {
      return page([record(0)], 'cx', { hasOlder: false });
    }

    if (!cursors.after) {
      return page(
        Array.from({ length: PAGE_SIZE }, (_, index) => record(index + 1)),
        `c${PAGE_SIZE}`,
      );
    }

    const start = Number(cursors.after.slice(1));

    return start >= MAX_RECORDS + 100
      ? page([], cursors.after)
      : page(
          Array.from({ length: PAGE_SIZE }, (_, i) => record(start + i + 1)),
          `c${start + PAGE_SIZE}`,
        );
  });

  await f.logs.reload();
  f.notify();
  await vi.runAllTimersAsync();
  expect(call).toBeGreaterThan(MAX_RECORDS / PAGE_SIZE);
  expect(f.logs.records()).toHaveLength(MAX_RECORDS);
  expect(f.logs.hasOlder()).toBe(true);
});

it('clears only this view, exports and pages back from the mark, and drops the mark on a restart gap', async () => {
  let newest = 2;
  const f = setup(async (_filter, cursors) => {
    if (cursors.before) {
      return page([], 'cx');
    }

    if (cursors.after === 'c2' && newest === 2) {
      return page([], 'c2');
    }

    if (cursors.after === 'c2') {
      return page([record(3)], 'c3');
    }

    if (cursors.after === 'c3') {
      return page([record(1, 'after restart')], 'n1', { gap: 'reset' });
    }

    return page([record(1), record(2)], 'c2', { hasOlder: true });
  });

  await f.logs.reload();
  f.logs.clear();
  expect(f.logs.records()).toEqual([]);
  expect(f.logs.cleared()).toBe(true);
  expect(f.logs.hasOlder()).toBe(false);
  expect(f.logs.exportUrl()).toContain('after=c2');

  newest = 3;
  f.notify();
  await vi.runAllTimersAsync();
  expect(f.logs.records().map((r) => r.id)).toEqual(['r3']);

  f.notify();
  await vi.runAllTimersAsync();
  expect(f.logs.cleared()).toBe(false);
  expect(f.logs.records().map((r) => r.message)).toEqual(['after restart']);
  expect(f.logs.exportUrl()).not.toContain('after=');
});

it('reports records lost to retention, filter errors and a disconnected stream', async () => {
  let mode: 'ok' | 'retention' | 'invalid' = 'ok';
  const f = setup(async (_filter, cursors) => {
    if (mode === 'invalid') {
      throw new HttpErrorResponse({ status: 422, error: { code: 'LOG_FILTER_INVALID' } });
    }

    return cursors.after ? page([record(50)], 'c50', { gap: 'retention' }) : page([record(1)], 'c1');
  });

  await f.logs.reload();
  mode = 'retention';
  f.notify();
  await vi.runAllTimersAsync();
  expect(f.logs.gap()).toBe('retention');
  expect(f.logs.records().map((r) => r.id)).toEqual(['r50']);

  f.logs.connection(true);
  expect(f.logs.state()).toBe('disconnected');
  f.logs.connection(false);
  expect(f.logs.state()).toBe('live');

  mode = 'invalid';
  f.logs.setTags('cdn');
  await vi.runAllTimersAsync();
  expect(f.logs.state()).toBe('failure');
  expect(f.logs.error()).toBe('logs.errors.LOG_FILTER_INVALID');
});

it('stops listening when the screen is left', async () => {
  const f = setup(async () => page([], 'c0'));

  await f.logs.reload();
  expect(f.listeners.size).toBe(1);
  destroy();
  expect(f.listeners.size).toBe(0);
});
