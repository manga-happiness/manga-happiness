import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { DEFAULT_USER_AGENT } from '@manga-happiness/extractor-sdk';
import type { JsonObject, OperationSnapshot, RunnerUpMessage } from '@manga-happiness/runtime-protocol';
import { CliArguments } from './cli-arguments.js';
import { Runner } from '../runner.js';
import { publicError } from '../../domain/services/public-error.js';
import { processLog } from '../stdio/capture-stdio.js';

const TERMINAL = new Set(['SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED', 'STREAMED', 'STREAM_FAILED']);

/**
 * Manual subcommands over the same runner implementation: `verify-package`, `search` and `pages`.
 * Each runs in a disposable runtime directory unless `--keep-session` names one to reuse.
 */
export async function runManualCommand(command: string, args: string[], print: (line: string) => void): Promise<number> {
  const options = new CliArguments(args);
  const keep = options.flag('keep-session');
  const runtimeDirectory = keep ? resolve(options.required('runtime-directory')) : await mkdtemp(join(tmpdir(), 'manga-runner-'));
  const results = new Map<string, (operation: OperationSnapshot) => void>();
  const runner = new Runner({
    packagesRoot: resolve(process.env.MANGA_PACKAGES_ROOT ?? options.required('packages-root')),
    runtimeDirectory,
    workers: 1,
    // Without a backend there is no solver to share a User-Agent with; `--user-agent` sets the one to use.
    userAgent: options.optional('user-agent') ?? DEFAULT_USER_AGENT,
    log: (line) => processLog.write({ level: 'info', message: line }),
    records: processLog,
    events: {
      publish: (message: Extract<RunnerUpMessage, { t: 'operation' | 'session' | 'intervention' }>) => {
        if (message.t === 'operation' && TERMINAL.has(message.operation.state)) {
          results.get(message.operation.operationId)?.(message.operation);
        }
      },
    },
    images: {
      stream: async (_operationId, _interactive, next) => {
        let bytes = 0;

        for (let chunk = await next(); chunk; chunk = await next()) {
          bytes += chunk.byteLength;
        }

        return bytes;
      },
    },
  });

  try {
    const revision = options.revision();
    const sourceId = revision.manifest.id;
    const revisionId = options.optional('revision') ?? `manual-${revision.hash.slice(0, 12)}`;
    const source = await runner.request({
      t: 'request',
      rid: 1,
      of: 'load-revision',
      operationId: 'manual-load',
      sourceId,
      revision: revisionId,
      ...revision,
    });

    if (command === 'verify-package') {
      print(JSON.stringify({ ok: true, source }));

      return 0;
    }

    await runner.request({ t: 'request', rid: 2, of: 'configure-network', routes: [{ sourceId, routeId: 'direct' }] });

    const input: JsonObject =
      command === 'search'
        ? { page: Number(options.optional('page') ?? '1'), query: options.optional('query') ?? '' }
        : { chapter: JSON.parse(options.required('chapter')) as JsonObject };
    const operationId = `manual-${Date.now()}`;
    const finished = new Promise<OperationSnapshot>((done) => results.set(operationId, done));

    await runner.submit({
      t: 'submit',
      operationId,
      sourceId,
      sourceRevision: revisionId,
      method: command === 'search' ? 'getSearchManga' : 'getPageList',
      input,
      wait: 'interactive',
      timeoutMs: Number(options.optional('timeout-ms') ?? '120000'),
    });
    const operation = await finished;

    print(JSON.stringify(operation.state === 'SUCCEEDED' ? { ok: true, result: operation.result } : { ok: false, error: operation.error }));

    return operation.state === 'SUCCEEDED' ? 0 : 2;
  } catch (error) {
    print(JSON.stringify({ ok: false, error: publicError(error) }));

    return 2;
  } finally {
    await runner.close().catch(() => {});

    if (!keep) {
      await rm(runtimeDirectory, { recursive: true, force: true });
    }
  }
}
