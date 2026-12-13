import { IMPIT_VERSION, loadImpit } from '@manga-happiness/source-runtime';
import type { ProcessLog } from '../application/ports/process-log.js';

/** Exit status of a runner whose network client did not load (`EX_SOFTWARE`); it never writes `hello`. */
export const NETWORK_CLIENT_EXIT_CODE = 70;

/**
 * Loads the Chrome-like HTTP client of the source traffic before the runner talks to anyone. A failure is logged
 * as one explicit error, with what was expected and where, and the runner does not fall back to another client.
 */
export async function loadNetworkClient(records: ProcessLog, load: () => Promise<unknown> = () => loadImpit()): Promise<boolean> {
  // impit attaches the underlying `require` failure (a missing platform package) only when asked to.
  process.env.IMPIT_VERBOSE ??= '1';

  try {
    await load();

    return true;
  } catch (error) {
    records.write({
      level: 'error',
      message:
        `The runner cannot start: its HTTP client for sources, impit ${IMPIT_VERSION}, did not load ` +
        `(platform ${process.platform}, architecture ${process.arch}, libc ${libc()}): ${failure(error)}. ` +
        'Without this client the runner cannot reach any source, and it does not use another one. ' +
        `The image must provide impit ${IMPIT_VERSION} and its native package for this platform in /opt/manga/node_modules.`,
    });

    return false;
  }
}

/** The C library the native addon must match: glibc with its version, musl, or none outside Linux. */
function libc(): string {
  if (process.platform !== 'linux') {
    return 'not applicable';
  }

  const header = (process.report.getReport() as { header?: { glibcVersionRuntime?: string } }).header;

  return header?.glibcVersionRuntime ? `glibc ${header.glibcVersionRuntime}` : 'musl or unknown';
}

/** The innermost cause of a load failure, first line only: the wrapper's own text lists every possible reason. */
function failure(error: unknown): string {
  let current = error;

  while (current instanceof Error && current.cause !== undefined) {
    current = current.cause;
  }

  const text = current instanceof Error ? `${current.name}: ${current.message}` : String(current);

  return (text.split('\n').find((line) => line.trim()) ?? text).trim().slice(0, 500);
}
