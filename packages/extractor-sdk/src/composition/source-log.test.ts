import { describe, expect, it, vi } from 'vitest';
import { ConsoleSourceLogger, createDefaultContext, sourceLog } from '../index.js';
import type { SourceLogger } from '../index.js';

describe('source logs', () => {
  it('uses the host logger when the context offers one', () => {
    const calls: unknown[] = [];
    const log: SourceLogger = {
      trace: (...args) => calls.push(['trace', ...args]),
      debug: (...args) => calls.push(['debug', ...args]),
      info: (...args) => calls.push(['info', ...args]),
      warn: (...args) => calls.push(['warn', ...args]),
      error: (...args) => calls.push(['error', ...args]),
    };
    const context = createDefaultContext({ log });

    sourceLog(context).warn('page without image', { cdn: 'b' });
    expect(context.log).toBe(log);
    expect(calls).toEqual([['warn', 'page without image', { cdn: 'b' }]]);
  });

  it('falls back to the console with the severity and the tags in the text', () => {
    const target = { debug: vi.fn(), info: vi.fn(), warn: vi.fn(), error: vi.fn() };
    const logger = new ConsoleSourceLogger(target);

    logger.warn('page without image', { cdn: 'b', layout: 'webtoon' });
    logger.trace('detail');
    logger.error('broken');
    expect(target.warn).toHaveBeenCalledWith('[warn] page without image cdn=b layout=webtoon');
    expect(target.debug).toHaveBeenCalledWith('[trace] detail');
    expect(target.error).toHaveBeenCalledWith('[error] broken');
  });

  it('keeps working in a context without the capability', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});

    try {
      const context = createDefaultContext();

      expect(context.log).toBeUndefined();
      expect(() => sourceLog(context).warn('still running', { step: '2' })).not.toThrow();
      expect(warn).toHaveBeenCalledWith('[warn] still running step=2');
    } finally {
      warn.mockRestore();
    }
  });
});
