import { Writable } from 'node:stream';
import { format } from 'node:util';
import type { ProcessLog } from '../../application/ports/process-log.js';
import { CONSOLE_LEVELS } from '../../infrastructure/logging/console-levels.js';
import { StreamProcessLog } from '../../infrastructure/logging/stream-process-log.js';

/*
 * Imported first by the entry point, before anything that could load source code: the protocol
 * keeps descriptor 1 for itself, and every other write to stdout or the console goes to stderr.
 *
 * Every console method writes one `ProcessLogLine` JSON per call to stderr, at the severity of the
 * method; raw writes to stdout stay unstructured text, which the backend keeps as `INFO`.
 *
 * The protocol writes through Node's own stdout stream, captured here. Node opens a stdout pipe
 * in non-blocking mode, so plain `fs` writes to descriptor 1 fail with EAGAIN as soon as the pipe
 * is full (a large image stream); the stream waits for the pipe instead.
 */
const stdout = process.stdout;
const writeStdout = stdout.write.bind(stdout) as (chunk: Uint8Array | string, callback: (error?: Error | null) => void) => boolean;

export const protocolStream: Writable = new Writable({
  write(chunk: Buffer, _encoding, callback) {
    writeStdout(chunk, (error) => callback(error ?? null));
  },
  final(callback) {
    callback();
  },
});

stdout.on('error', (error) => protocolStream.destroy(error));

/** The structured log of this process (runner or solver), on stderr. */
export const processLog: ProcessLog = new StreamProcessLog((line) => process.stderr.write(line));

for (const method of Object.keys(CONSOLE_LEVELS) as (keyof typeof CONSOLE_LEVELS)[]) {
  const level = CONSOLE_LEVELS[method];

  console[method] = (...values: unknown[]) => processLog.write({ level, message: format(...values) });
}

stdout.write = ((chunk: string | Uint8Array, ...rest: unknown[]) =>
  (process.stderr.write as (chunk: string | Uint8Array, ...rest: unknown[]) => boolean)(chunk, ...rest)) as typeof stdout.write;
