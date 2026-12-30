import { describe, expect, it } from 'vitest';
import { SourceError } from '@manga-happiness/extractor-sdk';
import type { BrowserRequest } from '@manga-happiness/extractor-sdk';
import { toThreadError } from '../../domain/services/wire-errors.js';
import type { SourceBinding } from '../../application/models/source-binding.js';
import type { RpcPort } from './rpc-port.js';
import { SourceWorkerHost } from './source-worker-host.js';

/** A worker host whose handlers the test calls directly, for a binding that may declare `browserAutomation`. */
function host(browserAutomation: boolean, run?: () => Promise<unknown>) {
  const handlers = new Map<string, (value: unknown, signal: AbortSignal) => unknown>();
  const binding = {
    key: 'b',
    sourceId: 'test.source',
    worker: { manifest: { capabilities: { browserAutomation } } },
    context: { browser: { resolve: async () => null, ...(run ? { run } : {}) } },
  } as unknown as SourceBinding;
  const workers = new SourceWorkerHost(() => binding, { write: () => {} });
  const rpc = {
    handle: (method: string, handler: (value: unknown, signal: AbortSignal) => unknown) => handlers.set(method, handler),
    call: async () => null,
  } as unknown as RpcPort;

  workers.attach(1, rpc);
  const call = (value: unknown) => Promise.resolve().then(() => handlers.get('browser.run')!(value, new AbortController().signal));

  return { workers, call };
}

const task = {
  binding: 'b',
  task: { url: 'https://source.test/', origin: 'https://source.test', reason: 'keys', timeoutMs: 5000 },
  run: 1,
};

describe('automatic browser tasks on the main thread', () => {
  it('refuses a source that does not declare browserAutomation', async () => {
    let ran = false;
    const { workers, call } = host(false, async () => {
      ran = true;
    });

    await expect(call(task)).rejects.toMatchObject({ code: 'UNSUPPORTED_CAPABILITY' });
    expect(ran).toBe(false);
    workers.close();
  });

  it('fails as unavailable when this runner cannot open automatic browsers', async () => {
    const { workers, call } = host(true);

    await expect(call(task)).rejects.toMatchObject({ code: 'BROWSER_UNAVAILABLE' });
    workers.close();
  });

  it('hands a declared task to the session browser', async () => {
    const { workers, call } = host(true, async () => 'keys');

    await expect(call(task)).resolves.toBe('keys');
    workers.close();
  });
});

describe('the session after a verification on the main thread', () => {
  it('reaches the worker before the answer, whatever the verification came to', async () => {
    const order: unknown[] = [];
    const handlers = new Map<string, (value: unknown, signal: AbortSignal) => Promise<unknown>>();
    const session = { id: 'session-1', generation: 1 };
    let fails = false;
    const verify = async () => {
      session.generation++;

      if (fails) {
        throw new SourceError('BROWSER_FAILED', 'Not verified');
      }

      return 'authorized';
    };
    const binding = {
      key: 'b',
      sourceId: 'test.source',
      worker: { manifest: { capabilities: {} } },
      context: { session, browser: { resolve: verify }, recovery: { recover: verify } },
    } as unknown as SourceBinding;
    const workers = new SourceWorkerHost(() => binding, { write: () => {} });

    workers.attach(1, {
      handle: (method: string, handler: (value: unknown, signal: AbortSignal) => Promise<unknown>) => handlers.set(method, handler),
      call: async () => null,
      notify: (method: string, args: unknown) => order.push([method, args]),
    } as unknown as RpcPort);
    const ask = async (method: string, value: object) =>
      order.push(
        await handlers.get(method)!({ binding: 'b', ...value }, new AbortController().signal).catch(
          (error: { code: string }) => error.code,
        ),
      );
    const request = { url: 'https://source.test/', origin: 'https://source.test', reason: 'reader', reference: {}, timeoutMs: 1000 };

    await ask('browser.resolve', { request, collect: 1, validate: 2 });
    await ask('recovery.recover', { error: toThreadError(new SourceError('CHALLENGE', 'Challenge')), retry: 3 });
    fails = true;
    await ask('browser.resolve', { request, collect: 1, validate: 2 });
    expect(order).toEqual([
      ['session', { binding: 'b', id: 'session-1', generation: 2 }],
      'authorized',
      ['session', { binding: 'b', id: 'session-1', generation: 3 }],
      'authorized',
      ['session', { binding: 'b', id: 'session-1', generation: 4 }],
      'BROWSER_FAILED',
    ]);
    workers.close();
  });
});

describe('the pages a source collects from', () => {
  // The pages of a relayed browser have the methods of both kinds, whoever drives the browser.
  const relayed = { imageUrls: async () => ['https://source.test/1.png'], pass: async () => true, goto: async () => {} };
  const collect = async (asked: 'collect' | 'automatic', action: string) => {
    const handlers = new Map<string, (value: unknown, signal: AbortSignal) => Promise<unknown>>();
    const binding = {
      key: 'b',
      sourceId: 'test.source',
      worker: { manifest: { capabilities: {} } },
      context: {
        session: { id: 's', generation: 1 },
        browser: {
          resolve: (request: BrowserRequest) => {
            const run = asked === 'collect' ? request.collect : request.automatic!.collect;

            return run(relayed as never, new AbortController().signal);
          },
        },
      },
    } as unknown as SourceBinding;
    const workers = new SourceWorkerHost(() => binding, { write: () => {} });
    const { signal } = new AbortController();

    workers.attach(1, {
      handle: (method: string, handler: (value: unknown, signal: AbortSignal) => Promise<unknown>) => handlers.set(method, handler),
      // The worker drives the page it was given with one action.
      call: (_method: string, { args }: { args: unknown[] }) =>
        handlers.get('page.call')!({ page: args[0], call: { action, check: 'turnstile' } }, signal),
      notify: () => {},
    } as unknown as RpcPort);

    try {
      return await handlers.get('browser.resolve')!(
        {
          binding: 'b',
          request: { url: 'https://source.test/', origin: 'https://source.test', reason: 'reader', reference: {}, timeoutMs: 1000 },
          collect: 1,
          validate: 2,
          automatic: { checks: ['turnstile'], collect: 3 },
        },
        signal,
      );
    } finally {
      workers.close();
    }
  };

  it('observes in the browser of a person and passes checks only in an automatic one', async () => {
    await expect(collect('collect', 'imageUrls')).resolves.toEqual({ urls: ['https://source.test/1.png'] });
    await expect(collect('collect', 'pass')).rejects.toMatchObject({ code: 'UNSUPPORTED_CAPABILITY' });
    await expect(collect('automatic', 'pass')).resolves.toEqual({ passed: true });
    await expect(collect('automatic', 'imageUrls')).rejects.toMatchObject({ code: 'UNSUPPORTED_CAPABILITY' });
  });
});
