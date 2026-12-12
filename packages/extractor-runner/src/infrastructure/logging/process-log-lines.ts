import {
  LOG_CONTEXT_KEYS,
  LOG_CONTEXT_VALUE_MAX,
  LOG_KEY_PATTERN,
  LOG_LEVELS,
  LOG_LINE_VERSION,
  LOG_MESSAGE_MAX,
  LOG_TAG_VALUE_MAX,
  LOG_TAGS_MAX,
} from '@manga-happiness/runtime-protocol';
import type { LogLevel, ProcessLogLine } from '@manga-happiness/runtime-protocol';
import type { ProcessLogRecord } from '../../application/models/process-log-record.js';

/** Longest line the backend reads whole; a longer one would be cut and kept as text. */
export const LOG_LINE_MAX_BYTES = 16 * 1024 - 1;
const TRUNCATED = ' [truncated]';
const tagKey = new RegExp(LOG_KEY_PATTERN);
// eslint-disable-next-line no-control-regex
const control = /[\u0000-\u001f\u007f-\u009f]/g;

export function isLogLevel(value: unknown): value is LogLevel {
  return typeof value === 'string' && (LOG_LEVELS as readonly string[]).includes(value);
}

/**
 * [record] as one `ProcessLogLine` JSON text without the newline, always valid for the contract
 * and at most [LOG_LINE_MAX_BYTES]: unknown context keys and tags out of format are dropped, tags
 * beyond the limit are cut and a long message is shortened with a mark.
 */
export function processLogLine(record: ProcessLogRecord, at: Date = new Date()): string {
  const line: ProcessLogLine = {
    v: LOG_LINE_VERSION,
    t: at.toISOString(),
    l: isLogLevel(record.level) ? record.level : 'info',
    m: '',
  };
  const ctx = Object.fromEntries(
    Object.entries(record.ctx ?? {}).filter(
      ([key, value]) =>
        (LOG_CONTEXT_KEYS as readonly string[]).includes(key) &&
        typeof value === 'string' &&
        value.length > 0 &&
        value.length <= LOG_CONTEXT_VALUE_MAX &&
        value.replace(control, '') === value,
    ),
  );
  const tags = Object.fromEntries(
    Object.entries(record.tags ?? {})
      .filter(([key, value]) => tagKey.test(key) && typeof value === 'string')
      .map(([key, value]) => [key, value.replace(control, '').slice(0, LOG_TAG_VALUE_MAX)])
      .slice(0, LOG_TAGS_MAX),
  );

  if (Object.keys(ctx).length > 0) {
    line.ctx = ctx;
  }

  if (Object.keys(tags).length > 0) {
    line.tags = tags;
  }

  let message = String(record.message);
  let cut = message.length > LOG_MESSAGE_MAX - TRUNCATED.length;

  message = message.slice(0, LOG_MESSAGE_MAX - TRUNCATED.length);

  for (;;) {
    line.m = cut ? message + TRUNCATED : message;
    const text = JSON.stringify(line);

    if (Buffer.byteLength(text) <= LOG_LINE_MAX_BYTES || message.length === 0) {
      return text;
    }

    cut = true;
    message = message.slice(0, Math.floor(message.length * 0.75));
  }
}
