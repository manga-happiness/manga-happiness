import { LOG_LEVELS } from '@manga-happiness/runtime-protocol';
import type { ProcessLogRecord } from '../../application/models/process-log-record.js';
import type { ProcessLog } from '../../application/ports/process-log.js';

interface Window {
  start: number;
  written: number;
  dropped: number;
}

const INFO = LOG_LEVELS.indexOf('info');

/**
 * Bounds the records of each source (those with `ctx.source`) before they reach [target]: below
 * `info` they are dropped, and each source writes at most [limit] per [windowMs], independently
 * of the others. The records dropped over the limit are reported once the window ends, as one
 * `warn` with the source and the count. Records of the runtime itself pass untouched.
 */
export class SourceLogBudget implements ProcessLog {
  private readonly windows = new Map<string, Window>();

  constructor(
    private readonly target: ProcessLog,
    private readonly now: () => number = Date.now,
    private readonly limit = 30,
    private readonly windowMs = 10_000,
  ) {}

  write(record: ProcessLogRecord): void {
    const source = record.ctx?.source;

    if (source === undefined) {
      this.target.write(record);

      return;
    }

    if (LOG_LEVELS.indexOf(record.level) < INFO) {
      return;
    }

    const now = this.now();
    let window = this.windows.get(source);

    if (!window || now - window.start >= this.windowMs) {
      if (window) {
        this.report(source, window);
      }

      window = { start: now, written: 0, dropped: 0 };
      this.windows.set(source, window);
    }

    if (window.written >= this.limit) {
      window.dropped++;

      return;
    }

    window.written++;
    this.target.write(record);
  }

  /** Reports and forgets the windows that ended; called periodically so a silent source reports too. */
  flush(): void {
    const now = this.now();

    for (const [source, window] of this.windows) {
      if (now - window.start >= this.windowMs) {
        this.windows.delete(source);
        this.report(source, window);
      }
    }
  }

  private report(source: string, window: Window): void {
    if (window.dropped > 0) {
      this.target.write({
        level: 'warn',
        message: `Source log budget exceeded: dropped=${window.dropped} record(s) in ${this.windowMs / 1000}s`,
        ctx: { source },
      });
    }
  }
}
