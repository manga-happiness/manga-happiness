import type { SourceLogger } from '@manga-happiness/extractor-sdk';
import type { CapturedLog } from '../../application/models/captured-log.js';

/**
 * A `SourceContext.log` for source tests: keeps every call's severity, message and tags, in
 * order, so a test reads what the source logged without reading the console.
 */
export class CapturingSourceLogger implements SourceLogger {
  private readonly captured: CapturedLog[] = [];

  /** Every record so far, oldest first. */
  get records(): readonly CapturedLog[] {
    return this.captured;
  }

  trace(message: string, tags?: Readonly<Record<string, string>>): void {
    this.capture('trace', message, tags);
  }

  debug(message: string, tags?: Readonly<Record<string, string>>): void {
    this.capture('debug', message, tags);
  }

  info(message: string, tags?: Readonly<Record<string, string>>): void {
    this.capture('info', message, tags);
  }

  warn(message: string, tags?: Readonly<Record<string, string>>): void {
    this.capture('warn', message, tags);
  }

  error(message: string, tags?: Readonly<Record<string, string>>): void {
    this.capture('error', message, tags);
  }

  /** The records of [level]. */
  at(level: CapturedLog['level']): CapturedLog[] {
    return this.captured.filter((record) => record.level === level);
  }

  clear(): void {
    this.captured.length = 0;
  }

  private capture(level: CapturedLog['level'], message: string, tags: Readonly<Record<string, string>> | undefined): void {
    this.captured.push({ level, message, tags: { ...tags } });
  }
}
