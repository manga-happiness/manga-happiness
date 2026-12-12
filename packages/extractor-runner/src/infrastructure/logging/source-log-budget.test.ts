import { describe, expect, it } from 'vitest';
import type { ProcessLogRecord } from '../../application/models/process-log-record.js';
import { SourceLogBudget } from './source-log-budget.js';

describe('source log budget', () => {
  const setup = () => {
    let now = 0;
    const written: ProcessLogRecord[] = [];
    const budget = new SourceLogBudget({ write: (record) => written.push(record) }, () => now, 30, 10_000);

    return { budget, written, advance: (ms: number) => (now += ms) };
  };

  it('limits a noisy source without losing another source and reports the count', () => {
    const { budget, written, advance } = setup();

    for (let index = 0; index < 1000; index++) {
      budget.write({ level: 'info', message: `noise ${index}`, ctx: { source: 'noisy' } });
    }

    budget.write({ level: 'error', message: 'real failure', ctx: { source: 'quiet' } });
    expect(written.filter((record) => record.ctx?.source === 'noisy')).toHaveLength(30);
    expect(written.at(-1)).toMatchObject({ level: 'error', message: 'real failure' });

    advance(9_999);
    budget.flush();
    expect(written.some((record) => record.message.includes('dropped='))).toBe(false);
    advance(1);
    budget.flush();
    expect(written.at(-1)).toEqual({
      level: 'warn',
      message: 'Source log budget exceeded: dropped=970 record(s) in 10s',
      ctx: { source: 'noisy' },
    });
    budget.write({ level: 'info', message: 'next window', ctx: { source: 'noisy' } });
    expect(written.at(-1)?.message).toBe('next window');
  });

  it('drops source records below info and never budgets the runtime', () => {
    const { budget, written } = setup();

    budget.write({ level: 'debug', message: 'debug', ctx: { source: 'a' } });
    budget.write({ level: 'trace', message: 'trace', ctx: { source: 'a' } });

    for (let index = 0; index < 100; index++) {
      budget.write({ level: 'debug', message: `runtime ${index}` });
    }

    expect(written).toHaveLength(100);
    expect(written.every((record) => record.ctx === undefined)).toBe(true);
  });

  it('reports the drops of a window when the source writes again after it', () => {
    const { budget, written, advance } = setup();

    for (let index = 0; index < 31; index++) {
      budget.write({ level: 'warn', message: 'w', ctx: { source: 'a' } });
    }

    advance(10_000);
    budget.write({ level: 'warn', message: 'later', ctx: { source: 'a' } });
    expect(written.slice(-2).map((record) => record.message)).toEqual(['Source log budget exceeded: dropped=1 record(s) in 10s', 'later']);
  });
});
