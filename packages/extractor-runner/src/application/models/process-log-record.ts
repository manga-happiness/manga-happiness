import type { LogContextKey, LogLevel } from '@manga-happiness/runtime-protocol';

/**
 * One log record of the runner, the solver or a worker before it becomes a `ProcessLogLine`.
 * `ctx` is set only by the runtime; `tags` are the free tags of a source.
 */
export interface ProcessLogRecord {
  level: LogLevel;
  message: string;
  ctx?: Partial<Record<LogContextKey, string>>;
  tags?: Readonly<Record<string, string>>;
}
