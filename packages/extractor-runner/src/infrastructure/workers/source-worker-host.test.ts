import { describe, expect, it } from 'vitest';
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
