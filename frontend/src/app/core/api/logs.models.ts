export const LOG_LEVELS = ['trace', 'debug', 'info', 'warn', 'error'] as const;
export type LogLevel = (typeof LOG_LEVELS)[number];

export const LOG_ORIGINS = ['backend', 'runner', 'solver'] as const;
export type LogOrigin = (typeof LOG_ORIGINS)[number];

/** Runtime context keys the server keeps; sources never set them. */
export const LOG_CONTEXT_KEYS = ['source', 'op', 'worker', 'wait', 'slot', 'job', 'check', 'intervention'] as const;
export type LogContextKey = (typeof LOG_CONTEXT_KEYS)[number];

/** Longest message text and tag filter the server accepts. */
export const LOG_FILTER_TEXT_MAX = 512;

/** Buffer size range of "Configurações do servidor", in MiB. */
export const LOG_BUFFER_MIN = 1;
export const LOG_BUFFER_MAX = 64;

export interface LogRecord {
  /** Opaque identity of the record. */
  id: string;
  /** Arrival time on the server, epoch milliseconds. */
  at: number;
  level: LogLevel;
  origin: LogOrigin;
  label?: string | null;
  logger: string;
  message: string;
  stack?: string | null;
  context: Partial<Record<LogContextKey, string>>;
  tags: Record<string, string>;
  truncated: boolean;
}

export type LogGap = 'reset' | 'retention';

export interface LogPage {
  records: LogRecord[];
  /** Opaque cursor to continue after this page. */
  cursor: string;
  /** Opaque cursor to page back before this page's first record. */
  olderCursor?: string | null;
  hasOlder: boolean;
  gap?: LogGap | null;
}

export interface LogContextFilter {
  key: LogContextKey;
  value: string;
}

/** The server-side filter of a log query; empty parts do not filter. */
export interface LogFilter {
  levels: readonly LogLevel[];
  text: string;
  origins: readonly LogOrigin[];
  context: readonly LogContextFilter[];
  /** Source tags `key=value` separated by spaces. */
  tags: string;
}

export interface LogSettings {
  bufferMegabytes: number;
}

/** The query string of [filter] plus cursors; blank text and empty lists are left out. */
export function logQuery(filter: LogFilter, cursors: { after?: string | null; before?: string | null; limit?: number } = {}): string {
  const params = new URLSearchParams();

  if (filter.levels.length > 0) {
    params.set('levels', filter.levels.join(','));
  }

  if (filter.text.trim()) {
    params.set('text', filter.text.trim());
  }

  if (filter.origins.length > 0) {
    params.set('origin', filter.origins.join(','));
  }

  for (const entry of filter.context) {
    params.append('ctx', `${entry.key}:${entry.value}`);
  }

  if (filter.tags.trim()) {
    params.set('tags', filter.tags.trim().replace(/\s+/g, ' '));
  }

  if (cursors.after) {
    params.set('after', cursors.after);
  }

  if (cursors.before) {
    params.set('before', cursors.before);
  }

  if (cursors.limit !== undefined) {
    params.set('limit', String(cursors.limit));
  }

  return params.toString();
}

/** Whether [value] is a buffer size the server accepts. */
export function validBufferSize(value: number): boolean {
  return Number.isInteger(value) && value >= LOG_BUFFER_MIN && value <= LOG_BUFFER_MAX;
}
