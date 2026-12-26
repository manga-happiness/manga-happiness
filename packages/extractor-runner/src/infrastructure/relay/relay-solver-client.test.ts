import { mkdtemp, readdir } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { beforeEach, describe, expect, it } from 'vitest';
import { InMemorySessionStore, SessionManager, SolverAttemptError } from '@manga-happiness/source-runtime';
import type { RuntimeSession, SolverPageRequest } from '@manga-happiness/source-runtime';
import type { ContractLevel, RunnerDownMessage, RunnerUpMessage } from '@manga-happiness/runtime-protocol';
import { validateMessage } from '@manga-happiness/runtime-protocol';
import { BackendRelay } from './backend-relay.js';
import { RelaySolverClient } from './relay-solver-client.js';
import { DeliveryFiles } from '../deliveries/delivery-files.js';

const url = 'https://source.test/work';
const trawl = { id: 'solver-2', name: 'trawl' };

describe('solvers relayed by the backend', () => {
  let runtime: string;
  let deliveries: DeliveryFiles;
  let sent: RunnerUpMessage[];
  let relay: BackendRelay;
  let client: RelaySolverClient;
  let session: RuntimeSession;
  let level: ContractLevel;

  const answer = (message: RunnerDownMessage) => relay.receive(validateMessage(level, 'runner', 'down', message));
  const files = () => readdir(join(runtime, 'deliveries')).catch(() => []);
  const agree = (agreed: ContractLevel) => {
    level = agreed;
    relay.level = agreed;
  };

  beforeEach(async () => {
    runtime = await mkdtemp(join(tmpdir(), 'relay-solver-'));
    deliveries = new DeliveryFiles(runtime);
    sent = [];
    relay = new BackendRelay((message) => sent.push(validateMessage(level, 'runner', 'up', message)));
    agree('1.4');
    client = new RelaySolverClient(relay, deliveries);
    session = await new SessionManager(new InMemorySessionStore()).open(
      { sourceId: 'test.relay', accountId: 'default', networkKey: 'direct' },
      { identity: { userAgent: 'Chrome/159', policy: 'allow-joint-update' } },
    );
  });

  it('names the solvers already tried and learns which one answered', async () => {
    const solving = client.solve(session, { interventionId: 'verification', url, exclude: ['solver-1'] });

    await expect.poll(() => sent.length).toBe(1);
    const asked = sent[0] as Extract<RunnerUpMessage, { t: 'need-solver' }>;

    expect(asked).toMatchObject({ t: 'need-solver', exclude: ['solver-1'] });
    answer({
      t: 'solver-granted',
      request: asked.request,
      userAgent: 'Firefox/159',
      delivery: await deliveries.write([{ url, cookie: 'cf_clearance=solved; Path=/' }]),
      challenge: true,
      solver: trawl,
    });
    await expect(solving).resolves.toMatchObject({ userAgent: 'Firefox/159', challenge: true, solver: trawl });
    expect(await files()).toEqual([]);
  });

  it('tells a solver that failed from a list without another', async () => {
    const error = { code: 'CHALLENGE_SOLVER_UNAVAILABLE', message: 'Offline', retryable: true };

    for (const solver of [trawl, undefined]) {
      const solving = client.solve(session, { interventionId: 'verification', url }).catch((failure: unknown) => failure);

      await expect.poll(() => sent.length).toBe(1);
      answer({ t: 'solver-failed', request: (sent.pop() as { request: string }).request, error, ...(solver ? { solver } : {}) });
      const failure = await solving;

      expect(failure).toBeInstanceOf(SolverAttemptError);
      expect((failure as SolverAttemptError).solver).toEqual(solver);
    }
  });

  it('asks an older backend without the fields it does not know, and tries no second solver', async () => {
    agree('1.3');
    const solving = client.solve(session, { interventionId: 'verification', url }).catch((failure: unknown) => failure);

    await expect.poll(() => sent.length).toBe(1);
    expect(sent[0]).not.toHaveProperty('exclude');
    answer({
      t: 'solver-failed',
      request: (sent[0] as { request: string }).request,
      error: { code: 'CHALLENGE_SOLVER_UNAVAILABLE', message: 'Offline', retryable: true },
    });
    expect(await solving).not.toBeInstanceOf(SolverAttemptError);
  });

  it('receives a page as one-use files, and releases the slot of one nobody waits for', async () => {
    const request: SolverPageRequest = { url, method: 'GET', solver: trawl.id, priority: 'interactive' };
    const delivering = client.deliver(session, request);

    await expect.poll(() => sent.length).toBe(1);
    const asked = sent[0] as Extract<RunnerUpMessage, { t: 'need-page' }>;

    expect(asked).toMatchObject({ t: 'need-page', url, method: 'GET', solver: trawl.id, wait: 'interactive' });
    const page = { url: `${url}/`, status: 404, contentType: 'text/html', body: 'gone' };

    answer({
      t: 'page-ready',
      request: asked.request,
      page: await deliveries.writePage(page),
      delivery: await deliveries.write([{ url, cookie: 'seen=1; Path=/' }]),
    });
    await expect(delivering).resolves.toEqual({ ...page, cookies: [{ url, cookie: 'seen=1; Path=/' }] });
    expect(await files()).toEqual([]);

    const controller = new AbortController();
    const cancelled = client.deliver(session, { ...request, signal: controller.signal });

    await expect.poll(() => sent.length).toBe(2);
    controller.abort(new Error('left'));
    await expect(cancelled).rejects.toThrow('left');
    expect(sent[2]).toEqual({ t: 'release-solver', request: (sent[1] as { request: string }).request });
    await expect.poll(files).toEqual([]);
  });
});
