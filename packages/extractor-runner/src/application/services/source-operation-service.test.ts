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
      session: { id: 'session-1', generation: 1 },
      controls: {
        waitingForSolver: (id: string) => waiting.solver.has(id),
        waitingForHuman: (id: string) => waiting.human.has(id),
        cancelOperation: (id: string) => cancelled.push(id),
      },
    },
    leases: { acquire: () => () => {} },
    references: { entries: () => [], apply: () => {}, clear: () => {} },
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
