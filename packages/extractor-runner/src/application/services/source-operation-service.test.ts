import { describe, expect, it } from 'vitest';
import type { OperationSnapshot } from '@manga-happiness/runtime-protocol';
import type { SourceBinding } from '../models/source-binding.js';
import type { SourceExecutor } from '../ports/source-executor.js';
import { SourceOperationService } from './source-operation-service.js';

/** An operation whose source never answers: only its deadline or a cancellation ends it. */
function harness(waiting: { human: Set<string>; solver: Set<string> }) {
  const operations = new Map<string, OperationSnapshot>();
  const cancelled: string[] = [];
  const binding = {
    key: 'test.source@rev-1',
    sourceId: 'test.source',
    revision: 'rev-1',
    context: {
      session: { id: 'session-1', generation: 1, configuredGeneration: 1 },
      controls: {
        waitingForSolver: (id: string) => waiting.solver.has(id),
        waitingForHuman: (id: string) => waiting.human.has(id),
        cancelOperation: (id: string) => cancelled.push(id),
      },
    },
    leases: { acquire: () => () => {} },
    references: { entries: () => [], has: () => false, apply: () => {}, clear: () => {} },
    worker: {},
  } as unknown as SourceBinding;
  const executor = {
    execute: (_request: unknown, signal: AbortSignal) =>
      new Promise((_resolve, reject) => signal.addEventListener('abort', () => reject(signal.reason as Error), { once: true })),
  } as unknown as SourceExecutor;
  const service = new SourceOperationService({
    bindings: { open: async () => binding, binding: () => binding },
    executor,
    events: {
      publish: (message) => {
        if (message.t === 'operation') {
          operations.set(message.operation.operationId, message.operation);
        }
      },
    },
    images: {} as never,
    claimBody: () => undefined,
    onSettled: () => {},
    now: Date.now,
    retention: 60000,
    maximum: 10,
  });
  const submit = (operationId: string, wait: 'interactive' | 'background') =>
    service.submit({
      t: 'submit',
      operationId,
      sourceId: 'test.source',
      sourceRevision: 'rev-1',
      method: 'getSearchManga',
      input: { page: 1, query: 'x' },
      wait,
      timeoutMs: 100,
    });

  return { service, operations, cancelled, submit };
}

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

describe('operation deadlines', () => {
  it('lets an interactive operation outlive its deadline while a person solves its intervention', async () => {
    const waiting = { human: new Set(['search']), solver: new Set<string>() };
    const { operations, cancelled, submit } = harness(waiting);

    await submit('search', 'interactive');
    await sleep(350);
    // The intervention's own deadline governs: the operation is still waiting and was never cancelled.
    expect(operations.get('search')?.state).toBe('RUNNING');
    expect(cancelled).toEqual([]);
    expect(operations.get('search')!.expiresAt).toBeGreaterThan(Date.now());

    // Once nobody is solving it anymore, the next deadline ends it as before.
    waiting.human.clear();
    await expect.poll(() => operations.get('search')?.state, { timeout: 1000 }).toBe('EXPIRED');
    expect(operations.get('search')?.error?.code).toBe('TIMEOUT');
    expect(cancelled).toEqual(['search']);
  });

  it('still ends an interactive operation waiting for the automatic solver at its deadline', async () => {
    const { operations, cancelled, submit } = harness({ human: new Set(), solver: new Set(['search']) });

    await submit('search', 'interactive');
    await expect.poll(() => operations.get('search')?.state, { timeout: 1000 }).toBe('EXPIRED');
    expect(operations.get('search')?.error?.code).toBe('CHALLENGE_SOLVER_TIMEOUT');
    expect(cancelled).toEqual(['search']);
  });
});

/** A source that answers at once: a chapter list, or a thumbnail image streamed from its worker. */
function answering(
  level: '1.1' | '1.2',
  answer: unknown,
  session = { id: 'session-1', generation: 1, configuredGeneration: 1 },
  working = () => {},
) {
  const operations = new Map<string, OperationSnapshot>();
  const streamed: Uint8Array[] = [];
  const binding = {
    key: 'test.source@rev-1',
    sourceId: 'test.source',
    revision: 'rev-1',
    context: { session, controls: { cancelOperation: () => {} } },
    leases: { acquire: () => () => {} },
    references: { entries: () => [], has: () => false, apply: () => {}, clear: () => {} },
    worker: {},
  } as unknown as SourceBinding;
  const chunks = [new Uint8Array([0xff, 0xd8, 0xff]), undefined];
  const executor = {
    execute: async () => {
      working();

      return answer;
    },
    readStream: async () => chunks.shift(),
    cancelStream: async () => {},
  } as unknown as SourceExecutor;
  const service = new SourceOperationService({
    bindings: { open: async () => binding, binding: () => binding },
    executor,
    events: {
      publish: (message) => {
        if (message.t === 'operation') {
          operations.set(message.operation.operationId, message.operation);
        }
      },
    },
    images: {
      stream: async (_operationId, _interactive, next) => {
        for (let chunk = await next(); chunk; chunk = await next()) {
          streamed.push(chunk);
        }

        return streamed.reduce((total, chunk) => total + chunk.byteLength, 0);
      },
    },
    claimBody: () => undefined,
    onSettled: () => {},
    now: Date.now,
    retention: 60000,
    maximum: 10,
    level,
  });

  return { service, operations, streamed };
}

const chapter = { sourceId: 'test.source', id: 'c1', mangaId: 'm1', url: 'https://source.test/c1', name: '1', metadata: {} };
const manga = { sourceId: 'test.source', id: 'm1', url: 'https://source.test/m1', title: 'M', metadata: {} };
const submitCommand = (method: string, input: Record<string, unknown>) => ({
  t: 'submit',
  operationId: method,
  sourceId: 'test.source',
  sourceRevision: 'rev-1',
  method,
  input,
  wait: 'interactive',
});

describe('chapter thumbnails', () => {
  const update = {
    value: {
      manga,
      chapters: [
        { ...chapter, thumbnailUrl: 'https://cdn.source.test/c1.jpg' },
        { ...chapter, id: 'c2', thumbnailUrl: 'https://user:secret@cdn.source.test/c2.jpg' },
      ],
    },
    references: { set: [], delete: [] },
  };
  const listing = submitCommand('getMangaUpdate', { manga, fetchDetails: false, fetchChapters: true });

  it('keeps public thumbnails and omits invalid ones at level 1.2', async () => {
    const { service, operations } = answering('1.2', update);

    await service.submit(listing);
    await expect.poll(() => operations.get('getMangaUpdate')?.state).toBe('SUCCEEDED');
    expect((operations.get('getMangaUpdate')!.result as { chapters: unknown[] }).chapters).toEqual([
      { ...chapter, thumbnailUrl: 'https://cdn.source.test/c1.jpg' },
      { ...chapter, id: 'c2' },
    ]);
  });

  it('drops thumbnails at level 1.1', async () => {
    const { service, operations } = answering('1.1', update);

    await service.submit(listing);
    await expect.poll(() => operations.get('getMangaUpdate')?.state).toBe('SUCCEEDED');
    expect((operations.get('getMangaUpdate')!.result as { chapters: unknown[] }).chapters).toEqual([chapter, { ...chapter, id: 'c2' }]);
  });

  it('streams the thumbnail bytes as an image operation', async () => {
    const { service, operations, streamed } = answering('1.2', {
      image: { contentType: 'image/jpeg', url: 'https://cdn.source.test/c1.jpg', body: { stream: 1, owner: 0 } },
      references: { set: [], delete: [] },
    });

    await service.submit(submitCommand('getChapterThumbnail', { chapter: { ...chapter, thumbnailUrl: 'https://cdn.source.test/c1.jpg' } }));
    await expect.poll(() => operations.get('getChapterThumbnail')?.state).toBe('STREAMED');
    expect(streamed).toEqual([new Uint8Array([0xff, 0xd8, 0xff])]);
  });
});

describe('identity changes during an operation', () => {
  const answer = { value: { page: 1, hasNextPage: false, items: [] }, references: { set: [], delete: [] } };

  /** An operation whose session changes to [after] while its source works. */
  async function changing(after: { generation: number; configuredGeneration: number }) {
    const session = { id: 'session-1', generation: 1, configuredGeneration: 1 };
    const { service, operations } = answering('1.2', answer, session, () => Object.assign(session, after));

    await service.submit(submitCommand('getSearchManga', { page: 1, query: 'x' }));
    await expect.poll(() => operations.get('getSearchManga')?.state).not.toBe('RUNNING');

    return operations.get('getSearchManga')!;
  }

  it('keeps the result when only the solution of its own challenge changed it', async () => {
    expect(await changing({ generation: 3, configuredGeneration: 1 })).toMatchObject({ state: 'SUCCEEDED' });
  });

  it('refuses the result when someone configured the session', async () => {
    expect(await changing({ generation: 2, configuredGeneration: 2 })).toMatchObject({ state: 'FAILED', error: { code: 'STALE_SESSION' } });
  });
});
