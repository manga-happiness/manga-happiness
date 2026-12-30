import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { spawn } from 'node:child_process';
import { mkdtemp, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { PassThrough } from 'node:stream';
import { fileURLToPath } from 'node:url';
import { validate, validateMessage } from '@manga-happiness/runtime-protocol';
import { encodeFrame } from './frames.js';
import { ProtocolOutput } from './protocol-output.js';
import { StdioHost } from './stdio-host.js';
import { Runner } from '../runner.js';
import {
  controlledModule,
  FIXTURE_USER_AGENT,
  IMAGE_BYTES,
  image,
  manifest,
  search,
  storePackage,
  TestServer,
  workerScript,
} from '../../../test/stdio-fixtures.js';

const main = fileURLToPath(new URL('../../../dist/composition/main.js', import.meta.url));
let server: TestServer;

beforeEach(async () => {
  server = await new TestServer().start();
});
afterEach(async () => {
  await server.close();
});

/** Splits the runner's output into validated JSON headers (chunk payloads are skipped). */
function frames(output: PassThrough) {
  const headers: Record<string, unknown>[] = [];
  const payloads = new Map<string, number>();
  let buffered = Buffer.alloc(0);

  output.on('data', (data: Buffer) => {
    buffered = Buffer.concat([buffered, data]);

    while (buffered.byteLength >= 4 && buffered.byteLength >= 4 + buffered.readUInt32BE(0)) {
      const frame = buffered.subarray(4, 4 + buffered.readUInt32BE(0));
      const newline = frame.indexOf(0x0a);
      const header = JSON.parse(frame.subarray(0, newline).toString('utf8')) as Record<string, unknown>;

      headers.push(validateMessage('1.0', 'runner', 'up', header));

      if (header.t === 'chunk') {
        payloads.set(String(header.op), (payloads.get(String(header.op)) ?? 0) + frame.byteLength - newline - 1);
      }

      buffered = buffered.subarray(4 + frame.byteLength);
    }
  });

  return { headers, payloads };
}

async function host() {
  const root = await mkdtemp(join(tmpdir(), 'host-packages-'));
  const runtime = await mkdtemp(join(tmpdir(), 'host-runtime-'));
  const hash = await storePackage(root, controlledModule(server.base));
  const input = new PassThrough();
  const output = new PassThrough();
  const seen = frames(output);
  const exits: number[] = [];

  new StdioHost({
    input,
    output: new ProtocolOutput(output),
    version: '1.0.0',
    runner: { runtimeDirectory: runtime, log: () => {}, workerScript },
    create: (options) => new Runner(options),
    exit: (code) => exits.push(code),
  }).start();
  const send = (header: object) => input.write(encodeFrame(header));
  const welcome = (settings = { workers: 2, heartbeatMs: 100, maxChunkBytes: 64 * 1024 }, level = '1.0', withRoutes = true) => {
    send({ t: 'welcome', level, generation: 1, packagesRoot: root, settings: { userAgent: FIXTURE_USER_AGENT, ...settings } });

    if (withRoutes) send({ t: 'request', rid: 50, of: 'configure-network', routes: [{ sourceId: manifest.id, routeId: 'direct' }] });
  };
  const load = () =>
    send({
      t: 'request',
      rid: 1,
      of: 'load-revision',
      operationId: 'load',
      sourceId: manifest.id,
      revision: 'rev-1',
      hash,
      packageVersion: 1,
      manifest,
    });
  const find = (predicate: (header: Record<string, unknown>) => boolean) => seen.headers.find(predicate);

  return { input, send, welcome, load, find, exits, root, hash, ...seen };
}

/** A source that declares accepted upstream IDs, stored next to the default one. */
async function acceptingSource(runner: Awaited<ReturnType<typeof host>>) {
  const accepting = { ...manifest, acceptedUpstreamSourceIds: ['784276282691018699', '2254206691424219256'] };
  const hash = await storePackage(runner.root, controlledModule(server.base, accepting), accepting);
  const load = (rid: number) =>
    runner.send({
      t: 'request',
      rid,
      of: 'load-revision',
      operationId: `load-${rid}`,
      sourceId: manifest.id,
      revision: 'rev-1',
      hash,
      packageVersion: 1,
      manifest: accepting,
    });
  const convert = (operationId: string, upstreamSourceId?: string) =>
    runner.send({
      t: 'submit',
      operationId,
      sourceId: manifest.id,
      sourceRevision: 'rev-1',
      method: 'upstream-identity',
      input: {
        mode: 'offline',
        direction: 'toLocal',
        ...(upstreamSourceId === undefined ? {} : { upstreamSourceId }),
        works: [{ key: 'w1', url: 'https://example.test/w1', chapters: [] }],
      },
      wait: 'background',
    });
  const operation = (operationId: string) =>
    [...runner.headers]
      .reverse()
      .find((header) => header.t === 'operation' && (header.operation as { operationId: string }).operationId === operationId) as
      { operation: { state: string; result?: { works: { manga: unknown }[] } } } | undefined;

  return { load, convert, operation };
}

describe('stdio composition', () => {
  it.each(['0.9', '2.0'])('rejects welcome on an unsupported protocol level %s', async (level) => {
    const runner = await host();

    runner.welcome(undefined, level, false);
    await expect.poll(() => runner.exits).toEqual([1]);
    expect(runner.find((header) => header.t === 'ready')).toBeUndefined();
  });

  it('refuses a source operation until the backend has supplied a route for it', async () => {
    const runner = await host();

    runner.welcome(undefined, '1.0', false);
    runner.load();
    await expect.poll(() => runner.find((h) => h.t === 'reply' && h.rid === 1)).toBeDefined();
    runner.send(search('missing-route', 'q'));
    await expect
      .poll(() => runner.find((h) => h.t === 'operation'))
      .toMatchObject({
        operation: { state: 'FAILED', error: { code: 'RUNTIME_UNAVAILABLE', retryable: true } },
      });
    runner.input.end();
  });

  it('handshakes, reports readiness and beats, then ends with stdin', async () => {
    const runner = await host();

    expect(runner.headers[0]).toMatchObject({
      t: 'hello',
      role: 'runner',
      contract: ['1.0', '1.1', '1.2', '1.3', '1.4', '1.5'],
      manifestVersions: [1],
    });
    runner.welcome();
    await expect.poll(() => runner.find((header) => header.t === 'ready')).toBeDefined();
    await expect.poll(() => runner.headers.filter((header) => header.t === 'heartbeat').length).toBeGreaterThan(2);
    runner.input.end();
    await expect.poll(() => runner.exits).toEqual([0]);
  });
  it('loads accepted upstream IDs and forwards the backup ID at level 1.0', async () => {
    const runner = await host();
    const source = await acceptingSource(runner);

    runner.welcome(undefined, '1.0');
    source.load(1);
    await expect.poll(() => runner.find((header) => header.t === 'reply' && header.rid === 1)).toBeDefined();
    source.convert('renamed', '2254206691424219256');
    await expect.poll(() => source.operation('renamed')?.operation.state).toBe('SUCCEEDED');
    expect(source.operation('renamed')!.operation.result!.works[0]!.manga).toEqual({ id: 'from-2254206691424219256' });
    runner.input.end();
  });
  it('ends the generation on bytes outside the frame format', async () => {
    const runner = await host();

    runner.welcome();
    runner.input.write('loose text\n');
    await expect.poll(() => runner.exits).toEqual([1]);
  });
  it('answers requests, refuses undeclared messages and runs submitted operations', async () => {
    const runner = await host();

    runner.welcome();
    runner.load();
    await expect.poll(() => runner.find((header) => header.t === 'reply' && header.rid === 1)).toBeDefined();
    runner.send({ t: 'request', rid: 7, of: 'snapshot' });
    await expect
      .poll(() => runner.find((header) => header.t === 'error' && header.rid === 7))
      .toMatchObject({
        error: { code: 'UNKNOWN_MESSAGE' },
      });
    runner.send({ ...search('s1', 'hello') });
    await expect
      .poll(() => runner.find((header) => header.t === 'operation' && (header.operation as { state: string }).state === 'SUCCEEDED'))
      .toBeDefined();
    runner.send({ ...search('s2', 'x'), sourceId: 'not.loaded' });
    await expect
      .poll(() => runner.find((header) => header.t === 'operation' && (header.operation as { operationId: string }).operationId === 's2'))
      .toMatchObject({ operation: { state: 'FAILED', error: { code: 'RUNTIME_UNAVAILABLE' } } });
    runner.input.end();
  });
  it('streams images as bounded chunks and honors pause and resume', async () => {
    const runner = await host();
    // Loading a source and delivering its first chunk both cross the worker boundary.
    const streamTimeout = { timeout: 10_000 };

    try {
      runner.welcome({ workers: 1, heartbeatMs: 1000, maxChunkBytes: 16 * 1024 });
      runner.load();
      await expect.poll(() => runner.find((header) => header.t === 'reply' && header.rid === 1), streamTimeout).toBeDefined();
      runner.send(image('img', 'held'));
      await expect.poll(() => server.waiting, streamTimeout).toBe(1);
      await expect.poll(() => runner.payloads.get('img') ?? 0, streamTimeout).toBeGreaterThan(0);
      runner.send({ t: 'pause', op: 'img' });
      server.release();
      // A read already in flight when the pause arrives may still deliver one chunk.
      await new Promise((resolve) => setTimeout(resolve, 300));
      const paused = runner.payloads.get('img')!;

      expect(paused).toBeLessThan(IMAGE_BYTES);
      await new Promise((resolve) => setTimeout(resolve, 400));
      expect(runner.payloads.get('img')).toBe(paused);
      expect(runner.find((header) => header.t === 'stream-end')).toBeUndefined();
      runner.send({ t: 'resume', op: 'img' });
      await expect
        .poll(() => runner.find((header) => header.t === 'stream-end'), streamTimeout)
        .toMatchObject({ op: 'img', bytes: IMAGE_BYTES });
      expect(runner.headers.filter((header) => header.t === 'chunk').every((header) => (header.n as number) <= 16 * 1024)).toBe(true);
    } finally {
      runner.input.end();
      server.release();
    }
  }, 35_000);
});

describe('runner process', () => {
  it('writes source console and HTTP logs on stderr without exposing private HTTP details', async () => {
    const root = await mkdtemp(join(tmpdir(), 'process-packages-'));
    const hash = await storePackage(root, controlledModule(server.base));
    const child = spawn(process.execPath, [main], {
      stdio: ['pipe', 'pipe', 'pipe'],
      env: { ...process.env, MANGA_RUNTIME_DIRECTORY: await mkdtemp(join(tmpdir(), 'process-runtime-')), MANGA_SOLVER_HEADLESS: 'true' },
    });
    const output = new PassThrough();
    const seen = frames(output);
    let stderr = '';

    child.stdout.pipe(output);
    child.stderr.on('data', (data: Buffer) => (stderr += data.toString()));
    const send = (header: object) => child.stdin.write(encodeFrame(header));

    try {
      await expect.poll(() => seen.headers[0], { timeout: 10000 }).toMatchObject({ t: 'hello' });
      send({
        t: 'welcome',
        level: '1.0',
        generation: 1,
        packagesRoot: root,
        settings: { workers: 1, heartbeatMs: 1000, maxChunkBytes: 65536, userAgent: FIXTURE_USER_AGENT },
      });
      send({
        t: 'request',
        rid: 1,
        of: 'load-revision',
        operationId: 'l',
        sourceId: manifest.id,
        revision: 'rev-1',
        hash,
        packageVersion: 1,
        manifest,
      });
      await expect.poll(() => seen.headers.find((header) => header.t === 'reply' && header.rid === 1), { timeout: 10000 }).toBeDefined();
      send({ t: 'request', rid: 2, of: 'configure-network', routes: [{ sourceId: manifest.id, routeId: 'direct' }] });
      send(search('noisy', 'console'));
      await expect
        .poll(
          () => seen.headers.find((header) => header.t === 'operation' && (header.operation as { state: string }).state === 'SUCCEEDED'),
          { timeout: 10000 },
        )
        .toBeDefined();
      expect(stderr).toContain('source text on stdout');
      // Every stderr line is a structured record; source output carries the operation's context.
      await expect.poll(() => stderr.includes('more text') && stderr.includes('Source HTTP 200')).toBe(true);
      const records = stderr
        .split('\n')
        .filter((line) => line.trim())
        .map((line) => validate<{ l: string; m: string; ctx?: Record<string, string> }>('ProcessLogLine', JSON.parse(line)));

      expect(records.find((record) => record.m === 'source text on stdout')).toMatchObject({
        l: 'info',
        ctx: { source: manifest.id, op: 'noisy', wait: 'interactive' },
      });
      expect(Object.keys(records.find((record) => record.m === 'more text')?.ctx ?? {})).toEqual(['worker']);
      expect(records.filter((record) => record.m.startsWith('Source HTTP '))).toEqual(
        [
          [404, 'error'],
          [503, 'error'],
          [302, 'warn'],
          [200, 'trace'],
        ].map(([status, level]) =>
          expect.objectContaining({
            l: level,
            m: `Source HTTP ${status} GET ${server.base}`,
            ctx: { source: manifest.id },
            tags: { method: 'GET', status: String(status) },
          }),
        ),
      );
      expect(stderr).not.toMatch(/private-(?:query|redirect|cookie|body|token)|\/private\//);

      for (const query of ['plain-forbidden', 'inert-forbidden', 'misclassified-forbidden']) {
        send(search(query, query));
        await expect
          .poll(() =>
            seen.headers.find((header) => {
              const operation = header.operation as { operationId: string; state: string } | undefined;

              return header.t === 'operation' && operation?.operationId === query && operation.state === 'FAILED';
            }),
          )
          .toMatchObject({ operation: { error: { code: 'HTTP_ERROR', httpStatus: 403 } } });
      }

      expect(seen.headers.some((header) => header.t === 'intervention')).toBe(false);
      expect(seen.headers.some((header) => header.t === 'need-solver')).toBe(false);
      expect(stderr).not.toContain('Source requested challenge recovery');

      send(search('real-403', 'challenge-forbidden'));
      await expect.poll(() => stderr.includes('Source requested challenge recovery (cf-mitigated)')).toBe(true);
      const recoveryLine = stderr.split('\n').find((line) => line.includes('Source requested challenge recovery'))!;

      expect(validate('ProcessLogLine', JSON.parse(recoveryLine))).toMatchObject({
        l: 'warn',
        ctx: { source: manifest.id, op: 'real-403' },
        tags: { evidence: 'cf-mitigated', status: '403' },
      });
      await expect
        .poll(() => seen.headers.find((header) => header.t === 'need-solver'))
        .toMatchObject({ t: 'need-solver', sourceId: manifest.id });

      send({
        t: 'solver-failed',
        request: seen.headers.find((header) => header.t === 'need-solver')!.request,
        error: { code: 'CHALLENGE_SOLVER_UNAVAILABLE', message: 'No automatic solver', retryable: true },
      });
      await expect
        .poll(() =>
          seen.headers.find((header) => {
            const operation = header.operation as { operationId: string; state: string } | undefined;

            return header.t === 'operation' && operation?.operationId === 'real-403' && operation.state === 'FAILED';
          }),
        )
        .toMatchObject({ operation: { error: { code: 'BROWSER_UNAVAILABLE' } } });
      expect(seen.headers.some((header) => header.t === 'intervention' || header.t === 'open-browser')).toBe(false);
    } finally {
      child.stdin.end();
      await new Promise((resolve) => child.once('exit', resolve));
    }

    expect(child.exitCode).toBe(0);
  }, 20000);
  it('verifies a package and searches a local fixture through the manual subcommands', async () => {
    const root = await mkdtemp(join(tmpdir(), 'cli-packages-'));
    const hash = await storePackage(root, controlledModule(server.base));
    const manifestFile = join(root, 'manifest.json');

    await writeFile(manifestFile, JSON.stringify(manifest));
    const run = (args: string[]) =>
      new Promise<{ code: number | null; stdout: string }>((resolve) => {
        const child = spawn(process.execPath, [main, ...args], { stdio: ['ignore', 'pipe', 'ignore'] });
        let stdout = '';

        child.stdout.on('data', (data: Buffer) => (stdout += data.toString()));
        child.once('exit', (code) => resolve({ code, stdout }));
      });
    const common = ['--packages-root', root, '--hash', hash, '--manifest', manifestFile];
    const verified = await run(['verify-package', ...common]);

    expect(verified.code).toBe(0);
    expect(JSON.parse(verified.stdout)).toMatchObject({ ok: true });
    const searched = await run(['search', ...common, '--query', 'cli']);

    expect(searched.code).toBe(0);
    expect(JSON.stringify(JSON.parse(searched.stdout))).toContain('Found cli');
    const refused = await run(['verify-package', '--packages-root', root, '--hash', 'e'.repeat(64), '--manifest', manifestFile]);

    expect(refused.code).toBe(2);
    expect(JSON.parse(refused.stdout)).toMatchObject({ ok: false, error: { code: 'PACKAGE_CONTENT_MISSING' } });
  }, 30000);
});
