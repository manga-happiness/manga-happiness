import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { spawn } from 'node:child_process';
import type { ChildProcessWithoutNullStreams } from 'node:child_process';
import { mkdtemp, readdir } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { validateMessage } from '@manga-happiness/runtime-protocol';
import type { ContractLevel } from '@manga-happiness/runtime-protocol';
import { encodeFrame } from '../stdio/frames.js';
import { FakeTrawl, TRAWL_USER_AGENT } from '../../../test/fake-trawl.js';
import { browserManifest, FIXTURE_USER_AGENT, siteCheckModule, storePackage, TestServer } from '../../../test/stdio-fixtures.js';

const dist = (path: string) => fileURLToPath(new URL(`../../../dist/${path}`, import.meta.url));
const solver = { id: 'trawl', name: 'My trawl' };
let server: TestServer;
let trawl: FakeTrawl;
const children: ChildProcessWithoutNullStreams[] = [];

beforeEach(async () => {
  server = await new TestServer().start();
  trawl = await new FakeTrawl().start();
});
afterEach(async () => {
  for (const child of children.splice(0)) {
    child.stdin.end();
    child.kill();
  }

  await Promise.all([server.close(), trawl.close()]);
});

function processOf(role: 'runner' | 'solver', level: ContractLevel, runtime: string, onMessage: (header: Record<string, unknown>) => void) {
  const script = dist(role === 'runner' ? 'composition/main.js' : 'composition/solver/main.js');
  const child = spawn(process.execPath, [script], {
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

      onMessage(validateMessage(level, role, 'up', JSON.parse(frame.subarray(0, frame.indexOf(0x0a)).toString('utf8'))));
      buffered = buffered.subarray(4 + frame.byteLength);
    }
  });

  return {
    child,
    stderr: () => stderr,
    send: (header: object) => {
      validateMessage(level, role, 'down', header);
      child.stdin.write(encodeFrame(header));
    },
  };
}

/** The test plays the backend: it has one solver for the checks of a site, unless the verification already tried it. */
async function bridge(level: ContractLevel = '1.5') {
  const root = await mkdtemp(join(tmpdir(), 'check-packages-'));
  const runtime = await mkdtemp(join(tmpdir(), 'check-runtime-'));
  const hash = await storePackage(root, siteCheckModule(server.base), browserManifest);
  const fromRunner: Record<string, unknown>[] = [];
  const frames: string[] = [];
  const pending = new Map<number, (header: Record<string, unknown>) => void>();
  let rid = 100;
  const solving = processOf('solver', level, runtime, (header) => {
    frames.push(JSON.stringify(header));

    if (header.t === 'reply' || header.t === 'error') {
      pending.get(header.rid as number)?.(header);
    } else if (header.t === 'browser-lost') {
      runner.send({ t: 'browser-closed', browser: header.browser, delivery: null, lost: true, solver });
    }
  });
  const ask = (request: Record<string, unknown>) =>
    new Promise<Record<string, unknown>>((resolve) => {
      const id = rid++;

      pending.set(id, resolve);
      solving.send({ t: 'request', rid: id, ...request });
    });
  const open = async ({ browser, exclude, ...rest }: Record<string, unknown>) => {
    if ((exclude as string[]).includes(solver.id)) {
      const error = { code: 'CHALLENGE_SOLVER_UNAVAILABLE', message: 'None left', retryable: true };

      runner.send({ t: 'browser-closed', browser, delivery: null, lost: true, error });

      return;
    }

    const session = { ...rest, browser, service: 'TRAWL', endpoint: trawl.endpoint } as Record<string, unknown>;

    for (const own of ['siteCheck', 'wait', 'deadline']) {
      delete session[own];
    }

    const answer = await ask({ of: 'open-browser', ...session });

    runner.send(
      answer.t === 'reply'
        ? { t: 'browser-opened', browser, solver, userAgent: (answer.data as { userAgent: string }).userAgent }
        : { t: 'browser-closed', browser, delivery: null, lost: true, error: answer.error, solver },
    );
  };
  const runner: ReturnType<typeof processOf> = processOf('runner', level, runtime, (header) => {
    fromRunner.push(header);
    frames.push(JSON.stringify(header));
    const { t, ...rest } = header;

    if (t === 'open-browser' && rest.siteCheck) {
      void open(rest);
    } else if (t === 'open-browser') {
      // Nobody drives a browser here: a host with a remote display loses it, any other never asks for one.
      runner.send({ t: 'browser-closed', browser: rest.browser, delivery: null, lost: true });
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

  await expect.poll(() => fromRunner[0], { timeout: 10000 }).toMatchObject({ t: 'hello' });
  solving.send({ t: 'welcome', level });
  runner.send({
    t: 'welcome',
    level,
    generation: 1,
    packagesRoot: root,
    settings: { workers: 1, heartbeatMs: 1000, maxChunkBytes: 65536, userAgent: FIXTURE_USER_AGENT, pageDeliverySources: [] },
  });
  runner.send({ t: 'request', rid: 2, of: 'configure-network', routes: [{ sourceId: browserManifest.id, routeId: 'direct' }] });
  runner.send({
    t: 'request',
    rid: 1,
    of: 'load-revision',
    operationId: 'l',
    sourceId: browserManifest.id,
    revision: 'rev-1',
    hash,
    packageVersion: 1,
    manifest: browserManifest,
  });
  await expect.poll(() => fromRunner.find((header) => header.t === 'reply' && header.rid === 1), { timeout: 10000 }).toBeDefined();

  const submit = (operationId: string, method: string, input: object) =>
    runner.send({
      t: 'submit',
      operationId,
      sourceId: browserManifest.id,
      sourceRevision: 'rev-1',
      method,
      input,
      wait: 'background',
      timeoutMs: 60000,
    });
  const chapter = { sourceId: browserManifest.id, id: 'c1', mangaId: 'w1', name: '1', url: `${server.base}/reader`, metadata: {} };
  const operation = (operationId: string) =>
    [...fromRunner]
      .reverse()
      .find((header) => header.t === 'operation' && (header.operation as { operationId: string }).operationId === operationId)
      ?.operation as { state: string; result?: Record<string, unknown>[]; error?: Record<string, unknown> } | undefined;
  const settled = async (operationId: string) => {
    await expect
      .poll(() => ['SUCCEEDED', 'FAILED', 'CANCELLED'].includes(operation(operationId)?.state ?? ''), { timeout: 30000 })
      .toBe(true);

    return operation(operationId)!;
  };

  return {
    runner,
    solving,
    fromRunner,
    frames,
    runtime,
    settled,
    list: (operationId: string) => submit(operationId, 'getPageList', { chapter }),
    image: (operationId: string, page: Record<string, unknown>) => submit(operationId, 'getImage', { page }),
  };
}

describe('checks of a site through the backend', () => {
  it('passes one without a person and goes on in the session of the browser that did', async () => {
    const run = await bridge();

    run.list('pages');
    const pages = await run.settled('pages');

    expect(pages).toMatchObject({ state: 'SUCCEEDED' });
    expect(pages.result).toHaveLength(2);
    expect(run.fromRunner.find(({ t }) => t === 'open-browser')).toMatchObject({
      siteCheck: true,
      human: false,
      exclude: [],
      wait: 'background',
    });
    expect(run.fromRunner.some(({ t, human }) => t === 'open-browser' && human)).toBe(false);
    // The page was authorized for the session as it is after the check, in the operation that asked for it.
    run.image('image', pages.result![0]!);
    expect((await run.settled('image')).error).toMatchObject({ code: 'HTTP_ERROR', httpStatus: 418 });
    const sessions = run.fromRunner.filter(({ t }) => t === 'session').map(({ session }) => session as Record<string, unknown>);

    expect(sessions.at(-1)).toMatchObject({ userAgentOrigin: 'SOLVER' });
    await expect.poll(() => trawl.sessions.size, { timeout: 5000 }).toBe(0);
    expect(trawl.names()).toEqual([
      'POST /sessions',
      'POST /sessions/:id/eval',
      'POST /sessions/:id/scrape',
      'POST /sessions/:id/eval',
      'POST /sessions/:id/solveCaptchas',
      'POST /sessions/:id/eval',
      'GET /sessions/:id/cookies',
      'DELETE /sessions/:id',
    ]);
    // Neither the cookies nor the page of the browser cross a frame or reach a log, and no delivery file is left.
    const everything = [...run.frames, run.runner.stderr(), run.solving.stderr()].join('\n');

    expect(everything).not.toMatch(/PRIVATE|127\.0\.0\.1:\d+\/sessions/);
    expect(run.runner.stderr()).toMatch(/My trawl passed the check of the site/);
    expect(await readdir(join(run.runtime, 'deliveries')).catch(() => [])).toEqual([]);
    expect(TRAWL_USER_AGENT).toContain('Firefox');
  }, 60000);

  it('ends with the wait the site imposes, and asks nobody', async () => {
    const run = await bridge();

    trawl.state = { limited: Date.now() + 6 * 60 * 60 * 1000 };
    run.list('limited');
    expect((await run.settled('limited')).error).toMatchObject({
      code: 'SOURCE_LIMITED',
      pausedUntil: trawl.state.limited,
      retryable: false,
    });
    expect(run.fromRunner.some(({ t, human }) => t === 'open-browser' && human)).toBe(false);
    expect(trawl.names()).not.toContain('POST /sessions/:id/solveCaptchas');
    await expect.poll(() => trawl.sessions.size, { timeout: 5000 }).toBe(0);
  }, 60000);

  it('closes the browser when the operation is cancelled during the check', async () => {
    const run = await bridge();
    let release = () => {};

    trawl.hold = new Promise((done) => (release = done));
    run.list('left');
    await expect.poll(() => trawl.names().includes('POST /sessions/:id/solveCaptchas'), { timeout: 20000 }).toBe(true);
    run.runner.send({ t: 'cancel', op: 'left' });
    expect((await run.settled('left')).state).toBe('CANCELLED');
    release();
    await expect.poll(() => trawl.sessions.size, { timeout: 10000 }).toBe(0);
  }, 60000);

  it('closes the browser when the solver process ends', async () => {
    const run = await bridge();

    trawl.hold = new Promise(() => {});
    run.list('ended');
    await expect.poll(() => trawl.names().includes('POST /sessions/:id/solveCaptchas'), { timeout: 20000 }).toBe(true);
    run.solving.child.stdin.end();
    await expect.poll(() => trawl.sessions.size, { timeout: 10000 }).toBe(0);
  }, 60000);

  it('never asks a backend of an earlier level for it', async () => {
    const run = await bridge('1.4');

    run.list('older');
    // A person has to do it, where this host can show one a browser.
    expect(['BROWSER_UNAVAILABLE', 'BROWSER_LOST']).toContain((await run.settled('older')).error?.code);
    expect(run.fromRunner.some(({ t, siteCheck }) => t === 'open-browser' && siteCheck)).toBe(false);
    expect(trawl.calls).toEqual([]);
    expect(run.runner.stderr()).toMatch(/Challenge solvers skipped: none is used for the checks/);
  }, 60000);
});
