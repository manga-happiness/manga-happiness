import { createServer } from 'node:http';
import type { Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { defineSource, SourceError } from '@manga-happiness/extractor-sdk';
import type { MangasPage, SourceContext } from '@manga-happiness/extractor-sdk';
import { createStandaloneContext, SolverQueue } from '../../index.js';
import type { OperationWait, SolverClient, SolverIdentityResult, SolverRequest, StandaloneContext } from '../../index.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';

const manifest = (id: string) => ({
  id,
  name: id,
  version: '1.0.0',
  manifestVersion: 1 as const,
  entrypoint: 'index.mjs',
  language: 'pt-BR',
  capabilities: {
    popular: false,
    latestUpdates: false,
    filters: false,
    dynamicFilters: false,
    preferences: false,
    browserVerification: false,
    imageUrlResolution: false,
  },
});
const unsupported = async () => {
  throw new SourceError('UNSUPPORTED_CAPABILITY', 'Fixture only implements search');
};

/** Solver double: every call waits for an explicit release and records concurrency. */
class GatedSolver implements SolverClient {
  calls: { sourceId: string; timeoutMs: number | undefined }[] = [];
  active = 0;
  maxActive = 0;
  private gates: (() => void)[] = [];

  async solve(session: RuntimeSession, request: SolverRequest): Promise<SolverIdentityResult> {
    this.calls.push({ sourceId: session.scope.sourceId, timeoutMs: request.timeoutMs });
    this.active++;
    this.maxActive = Math.max(this.maxActive, this.active);

    try {
      await new Promise<void>((resolve, reject) => {
        this.gates.push(resolve);
        request.signal?.addEventListener('abort', () => reject(request.signal?.reason), {
          once: true,
        });
      });
    } finally {
      this.active--;
    }

    return {
      generation: session.generation,
      userAgent: session.identity.userAgent,
      networkKey: session.scope.networkKey,
      cookies: [{ url: request.url, cookie: 'clearance=ok; Path=/' }],
    };
  }

  releaseNext(): void {
    this.gates.shift()?.();
  }
}

const settle = async () => {
  for (let index = 0; index < 20; index++) {
    await new Promise((resolve) => setImmediate(resolve));
  }
};

describe('process-wide challenge solver queue', () => {
  let server: Server;
  let base: string;
  let contexts: StandaloneContext[];
  let waits: Map<string, OperationWait>;
  let solver: GatedSolver;
  let queue: SolverQueue;

  beforeEach(async () => {
    contexts = [];
    waits = new Map();
    solver = new GatedSolver();
    queue = new SolverQueue(1);
    server = createServer((request, response) => {
      if (request.headers.cookie?.includes('clearance=ok')) {
        response.writeHead(200, { 'content-type': 'application/json' });
        response.end(JSON.stringify({ items: [], page: 1, hasNextPage: false }));

        return;
      }

      response.writeHead(403, { 'cf-mitigated': 'challenge', 'content-type': 'text/html' });
      response.end('<html>challenge</html>');
    });
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  });

  afterEach(async () => {
    await Promise.all(contexts.map((context) => context.close()));
    server.closeAllConnections();
    await new Promise<void>((resolve) => server.close(() => resolve()));
  });

  async function source(id: string) {
    const context = await createStandaloneContext({
      sourceId: id,
      solver,
      solverQueue: queue,
      waitOf: (operationId) => waits.get(operationId),
      requestsPerSecond: 100,
    });

    contexts.push(context);

    return {
      context,
      search(operationId: string, wait: OperationWait, signal?: AbortSignal) {
        waits.set(operationId, wait);

        return defineSource(manifest(id), (context: SourceContext) => ({
          async getSearchManga(_input, options) {
            const response = await context.http.request({
              url: `${base}/${id}`,
              ...(options?.signal ? { signal: options.signal } : {}),
            });

            if (!response.ok) {
              throw new SourceError('HTTP_ERROR', 'Still blocked');
            }

            return response.json() as Promise<MangasPage>;
          },
          getMangaUpdate: unsupported,
          getPageList: unsupported,
          getImage: unsupported,
        }))(context).getSearchManga({ page: 1 }, { operationId, ...(signal ? { signal } : {}) });
      },
    };
  }

  it('lets only one source call the solver at a time with the default limit', async () => {
    const first = await source('test.first');
    const second = await source('test.second');
    const results = Promise.all([first.search('op-1', { wait: 'interactive' }), second.search('op-2', { wait: 'interactive' })]);

    await vi.waitFor(() => expect(solver.calls).toHaveLength(1));
    await settle();
    expect(solver.calls).toHaveLength(1);
    solver.releaseNext();
    await vi.waitFor(() => expect(solver.calls).toHaveLength(2));
    solver.releaseNext();
    await results;
    expect(solver.maxActive).toBe(1);
  });

  it('serves a later interactive search before queued downloads', async () => {
    const running = await source('test.running');
    const download = await source('test.download');
    const search = await source('test.search');
    const all = [running.search('op-running', { wait: 'background' })];

    await vi.waitFor(() => expect(solver.calls).toHaveLength(1));
    all.push(download.search('op-download', { wait: 'background' }));
    await vi.waitFor(() => expect(download.context.controls.waitingForSolver('op-download')).toBe(true));
    all.push(search.search('op-search', { wait: 'interactive' }));
    await vi.waitFor(() => expect(search.context.controls.waitingForSolver('op-search')).toBe(true));
    expect(running.context.controls.waitingForSolver('op-running')).toBe(true);

    for (let index = 0; index < 3; index++) {
      solver.releaseNext();
      await vi.waitFor(() => expect(solver.calls.length).toBeGreaterThanOrEqual(Math.min(index + 2, 3)));
    }

    await Promise.all(all);
    expect(solver.calls.map((call) => call.sourceId)).toEqual(['test.running', 'test.search', 'test.download']);
    expect(search.context.controls.waitingForSolver('op-search')).toBe(false);
  });

  it('removes a cancelled interactive wait from the queue without calling the solver', async () => {
    const running = await source('test.busy');
    const cancelled = await source('test.cancelled');
    const first = running.search('op-busy', { wait: 'background' });

    await vi.waitFor(() => expect(solver.calls).toHaveLength(1));
    const controller = new AbortController();
    const pending = cancelled.search('op-cancelled', { wait: 'interactive' }, controller.signal);

    await vi.waitFor(() => expect(cancelled.context.controls.waitingForSolver('op-cancelled')).toBe(true));
    cancelled.context.controls.cancelOperation('op-cancelled');
    controller.abort(new SourceError('CANCELLED', 'User left'));
    await expect(pending).rejects.toMatchObject({ code: 'CANCELLED' });
    await settle();
    expect(queue.waiting).toBe(0);
    solver.releaseNext();
    await first;
    expect(solver.calls.map((call) => call.sourceId)).toEqual(['test.busy']);
  });

  it('limits the resolution to the remaining interactive deadline', async () => {
    const bounded = await source('test.bounded');
    const pending = bounded.search('op-bounded', {
      wait: 'interactive',
      deadline: Date.now() + 5000,
    });

    await vi.waitFor(() => expect(solver.calls).toHaveLength(1));
    expect(solver.calls[0]!.timeoutMs).toBeGreaterThan(0);
    expect(solver.calls[0]!.timeoutMs).toBeLessThanOrEqual(5000);
    solver.releaseNext();
    await pending;
  });

  it('does not bound the resolution when a background operation shares it', async () => {
    const shared = await source('test.shared');
    const download = shared.search('op-download', { wait: 'background' });
    const search = shared.search('op-search', {
      wait: 'interactive',
      deadline: Date.now() + 5000,
    });

    await vi.waitFor(() => expect(solver.calls).toHaveLength(1));
    await vi.waitFor(() => expect(shared.context.controls.waitingForSolver('op-search')).toBe(true));
    expect(solver.calls).toHaveLength(1);
    expect(solver.calls[0]!.timeoutMs).toBeUndefined();
    solver.releaseNext();
    await Promise.all([download, search]);
  });
});
