import type { SourceLogger } from '../../application/ports/source-logger.js';

type Level = keyof SourceLogger;

/** Console method of each severity, so standalone tools keep the console's own levels. */
const METHODS: Record<Level, 'debug' | 'info' | 'warn' | 'error'> = {
  trace: 'debug',
  debug: 'debug',
  info: 'info',
  warn: 'warn',
  error: 'error',
};

/** The fallback logger of a context without the capability: `[level] message key=value` on the console. */
export class ConsoleSourceLogger implements SourceLogger {
  constructor(private readonly target: Pick<Console, 'debug' | 'info' | 'warn' | 'error'> = console) {}

  trace(message: string, tags?: Readonly<Record<string, string>>): void {
    this.write('trace', message, tags);
  }

  debug(message: string, tags?: Readonly<Record<string, string>>): void {
    this.write('debug', message, tags);
  }

  info(message: string, tags?: Readonly<Record<string, string>>): void {
    this.write('info', message, tags);
  }

  warn(message: string, tags?: Readonly<Record<string, string>>): void {
    this.write('warn', message, tags);
  }

  error(message: string, tags?: Readonly<Record<string, string>>): void {
    this.write('error', message, tags);
  }

  private write(level: Level, message: string, tags: Readonly<Record<string, string>> | undefined): void {
    const suffix = Object.entries(tags ?? {})
      .map(([key, value]) => ` ${key}=${value}`)
      .join('');

    this.target[METHODS[level]](`[${level}] ${message}${suffix}`);
  }
}
