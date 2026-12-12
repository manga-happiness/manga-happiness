import { describe, expect, it } from 'vitest';
import { definitions, LOG_TAGS_MAX, messages, validate } from './index.js';
import type { ProcessLogLine } from './index.js';

const line: ProcessLogLine = {
  v: 1,
  t: '2026-12-03T10:15:30.123Z',
  l: 'warn',
  m: 'page without image',
  ctx: { source: 'pt.mangaflix', op: 'op-1', worker: '2', wait: 'interactive' },
  tags: { cdn: 'b', 'layout-mode': 'webtoon' },
};

describe('ProcessLogLine', () => {
  it('accepts a valid line, with and without context and tags', () => {
    expect(validate('ProcessLogLine', line)).toEqual(line);
    expect(validate('ProcessLogLine', { v: 1, t: '2026-12-03T10:15:30+01:00', l: 'info', m: '' })).toBeTruthy();
  });

  it('is not a protocol frame of any level', () => {
    expect(definitions.ProcessLogLine).toBeDefined();
    const names = Object.values(messages).flatMap((roles) =>
      Object.values(roles).flatMap((directions) => Object.values(directions).flatMap((table) => Object.values(table))),
    );

    expect(names).not.toContain('ProcessLogLine');
  });

  it.each([
    ['unknown severity', { ...line, l: 'fatal' }],
    ['unknown version', { ...line, v: 2 }],
    ['tag key out of format', { ...line, tags: { 'Bad Key': 'x' } }],
    ['tag key starting with a digit', { ...line, tags: { '1x': 'x' } }],
    ['tag value too long', { ...line, tags: { cdn: 'x'.repeat(65) } }],
    ['unknown context key', { ...line, ctx: { origin: 'solver' } }],
    ['extra property', { ...line, origin: 'solver' }],
    ['timestamp out of format', { ...line, t: 'yesterday' }],
    ['too many tags', { ...line, tags: Object.fromEntries(Array.from({ length: LOG_TAGS_MAX + 1 }, (_, i) => [`k${i}`, 'v'])) }],
  ])('refuses a line with %s', (_, value) => {
    expect(() => validate('ProcessLogLine', value)).toThrow();
  });
});
