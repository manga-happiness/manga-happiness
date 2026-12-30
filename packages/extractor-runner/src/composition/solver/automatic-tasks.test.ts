import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { spawn } from 'node:child_process';
import type { ChildProcessWithoutNullStreams } from 'node:child_process';
import { mkdtemp } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { validateMessage } from '@manga-happiness/runtime-protocol';
import { encodeFrame } from '../stdio/frames.js';
import { automationManifest, automationModule, FIXTURE_USER_AGENT, storePackage, TestServer } from '../../../test/stdio-fixtures.js';

const dist = (path: string) => fileURLToPath(new URL(`../../../dist/${path}`, import.meta.url));
const detector = new URL('../../../test/detect-playwright.mjs', import.meta.url).href;
const level = '1.3';
let server: TestServer;
const children: ChildProcessWithoutNullStreams[] = [];

beforeEach(async () => {
  server = await new TestServer().start();
});
afterEach(async () => {
  for (const child of children.splice(0)) {
    child.stdin.end();
    child.kill();
  }

  await server.close();
});

function processOf(role: 'runner' | 'solver', script: string, runtime: string, onMessage: (header: Record<string, unknown>) => void) {
  const child = spawn(process.execPath, ['--import', detector, script], {
    env: { ...process.env, MANGA_RUNTIME_DIRECTORY: runtime, MANGA_SOLVER_HEADLESS: 'true' },
  });
  let buffered = Buffer.alloc(0);
  let stderr = '';

  children.push(child);
  child.stderr.on('data', (data: Buffer) => (stderr += data.toString()));
  child.stdout.on('data', (data: Buffer) => {
    buffered = Buffer.concat([buffered, data]);

    while (buffered.byteLength >= 4 && buffered.byteLength >= 4 + buffered.readUInt32BE(0)) {
      const frame = buffered.subarray(4, 4 + buffered.readUInt32BE(0));
      const header = JSON.parse(frame.subarray(0, frame.indexOf(0x0a)).toString('utf8')) as Record<string, unknown>;

      onMessage(validateMessage(level, role, 'up', header));
      buffered = buffered.subarray(4 + frame.byteLength);
    }
  });

  return {
    stderr: () => stderr,
    send: (header: object) => {
      validateMessage(level, role, 'down', header);
      child.stdin.write(encodeFrame(header));
    },
  };
}

/**
 * The test plays the backend at level 1.3: it relays the runner's automatic browsers to a headless solver.
 * [hold] keeps an `open-browser` waiting for its slot until the test grants it.
 */
async function bridge(hold = false) {
  const root = await mkdtemp(join(tmpdir(), 'task-packages-'));
  const runtime = await mkdtemp(join(tmpdir(), 'task-runtime-'));
  const hash = await storePackage(root, automationModule(server.base), automationManifest);
  const fromRunner: Record<string, unknown>[] = [];
  const held: (() => void)[] = [];
  let rid = 100;
  const pending = new Map<number, (header: Record<string, unknown>) => void>();
  // eslint-disable-next-line prefer-const
  let runner: ReturnType<typeof processOf>;
  const solver = processOf('solver', dist('composition/solver/main.js'), runtime, (header) => {
    if (header.t === 'reply' || header.t === 'error') {
      pending.get(header.rid as number)?.(header);
    } else if (header.t === 'browser-lost') {
      runner.send({ t: 'browser-closed', browser: header.browser, delivery: null, lost: true });
    }
  });
  const ask = (request: Record<string, unknown>) =>
    new Promise<Record<string, unknown>>((resolve) => {
      const id = rid++;

      pending.set(id, resolve);
      solver.send({ t: 'request', rid: id, ...request });
    });

  runner = processOf('runner', dist('composition/main.js'), runtime, (header) => {
    fromRunner.push(header);
    const { t, ...rest } = header;

    if (t === 'open-browser') {
      // The solver gets the browser session; the wait class is for the backend's queue.
      const session = { ...rest };

      delete session.wait;
      delete session.deadline;
      const open = () =>
        void ask({ of: 'open-browser', ...session }).then((answer) =>
          runner.send(
            answer.t === 'reply'
              ? { t: 'browser-opened', browser: rest.browser }
              : { t: 'browser-closed', browser: rest.browser, delivery: null, lost: true, error: answer.error },
          ),
        );

      if (hold) {
        held.push(open);
      } else {
        open();
      }
    } else if (t === 'browser-call') {
      void ask({ of: 'browser', browser: rest.browser, request: rest.request }).then((answer) =>
        runner.send(
          answer.t === 'reply'
            ? { t: 'browser-result', call: rest.call, result: answer.data }
            : { t: 'browser-error', call: rest.call, error: answer.error },
        ),
      );
    } else if (t === 'close-browser') {
      void ask({ of: 'close-browser', browser: rest.browser, collectCookies: false }).then(() =>
        runner.send({ t: 'browser-closed', browser: rest.browser, delivery: null, lost: false }),
      );
    }
  });
  await expect
    .poll(() => fromRunner[0], { timeout: 10000 })
    .toMatchObject({ t: 'hello', contract: ['1.0', '1.1', '1.2', '1.3', '1.4', '1.5'] });
  solver.send({ t: 'welcome', level, settings: { flareSolverrTimeoutMs: 60000 } });
  runner.send({
    t: 'welcome',
    level,
    generation: 1,
    packagesRoot: root,
    settings: { workers: 1, heartbeatMs: 1000, maxChunkBytes: 65536, userAgent: FIXTURE_USER_AGENT },
  });
  runner.send({ t: 'request', rid: 2, of: 'configure-network', routes: [{ sourceId: automationManifest.id, routeId: 'direct' }] });
  runner.send({
    t: 'request',
    rid: 1,
    of: 'load-revision',
    operationId: 'l',
    sourceId: automationManifest.id,
    revision: 'rev-1',
    hash,
    packageVersion: 1,
    manifest: automationManifest,
  });
  await expect
    .poll(() => fromRunner.find((header) => header.t === 'reply' && header.rid === 1), { timeout: 10000 })
    .toMatchObject({ data: { source: { capabilities: { browserAutomation: true } } } });

  const search = (operationId: string, query: string) =>
    runner.send({
      t: 'submit',
      operationId,
      sourceId: automationManifest.id,
      sourceRevision: 'rev-1',
      method: 'getSearchManga',
      input: { page: 1, query },
      wait: 'background',
      timeoutMs: 60000,
    });
  const operation = (operationId: string) =>
    [...fromRunner]
      .reverse()
      .find((header) => header.t === 'operation' && (header.operation as { operationId: string }).operationId === operationId) as
      { operation: { state: string; result?: { items: { title: string }[] }; error?: { code: string } } } | undefined;

  return { runner, fromRunner, held, search, operation };
}

describe('automatic browser tasks through the backend', () => {
  it('runs the task in a headless solver without any verification', async () => {
    const { fromRunner, search, operation } = await bridge();

    search('keys', 'title');
    await expect.poll(() => operation('keys')?.operation.state, { timeout: 60000 }).toBe('SUCCEEDED');
    expect(operation('keys')!.operation.result!.items[0]!.title).toBe('images:2');
    expect(fromRunner.find((header) => header.t === 'open-browser')).toMatchObject({
      human: false,
      wait: 'background',
      language: 'en-US',
    });
    expect(fromRunner.find((header) => header.t === 'open-browser')).not.toHaveProperty('interventionId');
    expect(fromRunner.some((header) => header.t === 'intervention' || header.t === 'need-solver')).toBe(false);
    expect(fromRunner.some((header) => header.t === 'close-browser')).toBe(true);
  }, 90000);

  it('ends a task past its time with a typed browser failure and closes its browser', async () => {
    const { fromRunner, search, operation } = await bridge();

    search('late', 'slow');
    await expect.poll(() => operation('late')?.operation.state, { timeout: 60000 }).toBe('FAILED');
    expect(operation('late')!.operation.error!.code).toBe('BROWSER_FAILED');
    await expect.poll(() => fromRunner.some((header) => header.t === 'close-browser'), { timeout: 10000 }).toBe(true);
  }, 90000);

  it('frees the slot when the operation is cancelled while it waits or runs', async () => {
    const waiting = await bridge(true);

    waiting.search('queued', 'title');
    await expect.poll(() => waiting.fromRunner.some((header) => header.t === 'open-browser'), { timeout: 30000 }).toBe(true);
    waiting.runner.send({ t: 'cancel', op: 'queued' });
    await expect.poll(() => waiting.operation('queued')?.operation.state, { timeout: 10000 }).toBe('CANCELLED');
    // Leaving the queue tells the backend to drop the waiting browser.
    await expect.poll(() => waiting.fromRunner.some((header) => header.t === 'close-browser'), { timeout: 10000 }).toBe(true);

    const running = await bridge();

    running.search('running', 'hang');
    await expect.poll(() => running.fromRunner.some((header) => header.t === 'open-browser'), { timeout: 30000 }).toBe(true);
    await new Promise((resolve) => setTimeout(resolve, 2000));
    running.runner.send({ t: 'cancel', op: 'running' });
    await expect.poll(() => running.operation('running')?.operation.state, { timeout: 10000 }).toBe('CANCELLED');
    await expect.poll(() => running.fromRunner.some((header) => header.t === 'close-browser'), { timeout: 10000 }).toBe(true);
  }, 120000);

  it('evaluates scripts in the solver and answers failures by reason only', async () => {
    const runtime = await mkdtemp(join(tmpdir(), 'evaluate-runtime-'));
    const replies = new Map<number, Record<string, unknown>>();
    const solver = processOf('solver', dist('composition/solver/main.js'), runtime, (header) => {
      if (header.t === 'reply' || header.t === 'error') {
        replies.set(header.rid as number, header);
      }
    });
    let rid = 1;
    const ask = async (request: Record<string, unknown>) => {
      const id = rid++;

      solver.send({ t: 'request', rid: id, ...request });
      await expect.poll(() => replies.get(id), { timeout: 30000 }).toBeDefined();

      return replies.get(id)!;
    };
    const evaluate = (script: string, argument?: unknown) =>
      ask({
        of: 'browser',
        browser: 'task-1',
        request: { action: 'evaluate', script, ...(argument === undefined ? {} : { argument }), timeoutMs: 10000 },
      });

    await new Promise((resolve) => setTimeout(resolve, 500));
    solver.send({ t: 'welcome', level, settings: { flareSolverrTimeoutMs: 60000 } });
    expect(
      await ask({
        of: 'open-browser',
        browser: 'task-1',
        sourceId: 'test.automation',
        sessionId: 'session-1',
        sessionGeneration: 1,
        url: `${server.base}/page`,
        identity: { userAgent: FIXTURE_USER_AGENT, policy: 'allow-joint-update' },
        human: false,
        timeoutMs: 30000,
        language: 'pt-BR',
      }),
    ).toMatchObject({ t: 'reply', data: { browser: 'task-1', vnc: false } });
    await ask({ of: 'browser', browser: 'task-1', request: { action: 'goto', url: `${server.base}/page` } });

    expect(await evaluate('(input) => ({ prefix: input, images: document.images.length })', 'utl')).toMatchObject({
      data: { value: { prefix: 'utl', images: 2 } },
    });
    expect(await evaluate('() => navigator.languages.join()')).toMatchObject({ data: { value: 'pt-BR,pt,en-US,en' } });
    expect(await evaluate('() => { throw new Error("PRIVATE-PAGE-TEXT") }')).toMatchObject({ data: { failure: 'SCRIPT_ERROR' } });
    expect(await evaluate('() => () => 1')).toMatchObject({ data: { failure: 'NOT_JSON' } });
    expect(await evaluate(`() => "x".repeat(${1024 * 1024 + 1})`)).toMatchObject({ data: { failure: 'RESULT_TOO_LARGE' } });
    expect(
      await ask({
        of: 'browser',
        browser: 'task-1',
        request: { action: 'evaluate', script: '() => new Promise(() => {})', timeoutMs: 500 },
      }),
    ).toMatchObject({ data: { failure: 'TIMEOUT' } });
    expect(JSON.stringify([...replies.values()])).not.toContain('PRIVATE-PAGE-TEXT');
    expect(solver.stderr()).not.toContain('PRIVATE-PAGE-TEXT');
    await ask({ of: 'close-browser', browser: 'task-1', collectCookies: false });
  }, 90000);
});
