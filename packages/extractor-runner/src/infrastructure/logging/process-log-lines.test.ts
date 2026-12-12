import { describe, expect, it } from 'vitest';
import { validate } from '@manga-happiness/runtime-protocol';
import { CONSOLE_LEVELS } from './console-levels.js';
import { LOG_LINE_MAX_BYTES, processLogLine } from './process-log-lines.js';
import { StreamProcessLog } from './stream-process-log.js';

const at = new Date('2026-12-03T10:15:30.123Z');

describe('process log lines', () => {
  it('writes one valid line for every console method with its severity', () => {
    const lines: string[] = [];
    const log = new StreamProcessLog(
      (line) => lines.push(line),
      () => at,
    );

    for (const level of Object.values(CONSOLE_LEVELS)) {
      log.write({ level, message: 'message' });
    }

    expect(lines.every((line) => line.endsWith('\n') && !line.slice(0, -1).includes('\n'))).toBe(true);
    const parsed = lines.map((line) => validate<{ l: string }>('ProcessLogLine', JSON.parse(line)));

    expect(parsed.map((line) => line.l)).toEqual(['info', 'info', 'info', 'warn', 'error', 'debug', 'debug']);
    expect(CONSOLE_LEVELS.trace).toBe('debug');
  });

  it('keeps only known context keys and tags in format, at most eight', () => {
    const tags = Object.fromEntries(Array.from({ length: 12 }, (_, index) => [`k${index}`, 'v']));
    const line = JSON.parse(
      processLogLine(
        {
          level: 'warn',
          message: 'm',
          ctx: { source: 'pt.a', op: 'op-1', origin: 'solver' } as never,
          tags: { 'Bad Key': 'x', cdn: 'b\u0007'.padEnd(80, 'x'), ...tags },
        },
        at,
      ),
    );

    expect(() => validate('ProcessLogLine', line)).not.toThrow();
    expect(line.ctx).toEqual({ source: 'pt.a', op: 'op-1' });
    expect(Object.keys(line.tags)).toHaveLength(8);
    expect(line.tags.cdn).toBe('b'.padEnd(64, 'x'));
    expect(line.tags['Bad Key']).toBeUndefined();
  });

  it('shortens a long message so the line fits what the backend reads whole', () => {
    for (const message of ['x'.repeat(40_000), 'ç'.repeat(15_000), '"'.repeat(15_000)]) {
      const text = processLogLine({ level: 'error', message }, at);
      const line = validate<{ m: string }>('ProcessLogLine', JSON.parse(text));

      expect(Buffer.byteLength(text)).toBeLessThanOrEqual(LOG_LINE_MAX_BYTES);
      expect(line.m.endsWith(' [truncated]')).toBe(true);
    }
  });
});
