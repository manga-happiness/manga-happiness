import type { LogLevel } from '@manga-happiness/runtime-protocol';

/**
 * Severity of each console method: `log` and `dir` inform, `trace` prints a stack and is debug.
 * Kept free of runtime-protocol values, so workers can use it without loading the contract.
 */
export const CONSOLE_LEVELS = {
  log: 'info',
  info: 'info',
  dir: 'info',
  warn: 'warn',
  error: 'error',
  debug: 'debug',
  trace: 'debug',
} as const satisfies Record<string, LogLevel>;
