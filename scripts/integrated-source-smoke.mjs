import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { randomBytes, createHash } from 'node:crypto';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { createServer } from 'node:net';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../', import.meta.url));
const runId = new Date().toISOString().replace(/[:.]/g, '-');
const output = path.join(root, '.build/integrated-source-smoke', runId);

await mkdir(output, { recursive: true });
const report = {
  evidenceType: 'real-network-integrated',
  startedAt: new Date().toISOString(),
  runs: [],
};
const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
let cancelled = false;

process.once('SIGINT', () => {
  cancelled = true;
});
process.once('SIGTERM', () => {
  cancelled = true;
});
const save = () => writeFile(path.join(output, 'report.json'), JSON.stringify(report, null, 2));

for (const [sourceId, query] of [
  ['pt.toonlivre', ''],
  ['pt.mangaflix', 'One Piece'],
]) {
  if (cancelled) {
    break;
  }

  const project = `manga-happiness-real-${randomBytes(6).toString('hex')}`;
  const listener = createServer();

  await new Promise((resolve) => listener.listen(0, '127.0.0.1', resolve));
  const port = listener.address().port;

  await new Promise((resolve) => listener.close(resolve));
  const base = `http://127.0.0.1:${port}`;
  const environment = {
    ...process.env,
    MANGA_HTTP_PORT: String(port),
    MANGA_LISTEN_ADDRESS: '127.0.0.1',
    MANGA_PUBLIC_URL: base,
  };
  const command = (args) =>
    new Promise((resolve, reject) => {
      const child = spawn('docker', ['compose', '-p', project, '-f', 'infra/compose.yaml', ...args], {
        cwd: root,
        env: environment,
        windowsHide: true,
        stdio: ['ignore', 'pipe', 'pipe'],
      });
      let result = '';
      const timeout = setTimeout(() => {
        child.kill();
        reject(new Error('COMPOSE_TIMEOUT'));
      }, 120000);

      child.stdout.on('data', (data) => {
        result += data;
      });
      child.stderr.on('data', (data) => {
        result += data;
      });
      child.once('error', (error) => {
        clearTimeout(timeout);
        reject(error);
      });
      child.once('exit', (code) => {
        clearTimeout(timeout);

        if (code === 0) {
          resolve(result);
        } else {
          reject(new Error(`COMPOSE_${args[0]}_FAILED`));
        }
      });
    });
  const api = async (route, method = 'GET', body) => {
    if (cancelled) {
      throw new Error('CANCELLED');
    }

    const response = await fetch(base + '/api' + route, {
      method,
      ...(body === undefined ? {} : { headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) }),
      signal: AbortSignal.timeout(15000),
    });
    const value = await response.json();

    if (!response.ok) {
      throw new Error(value.code ?? `APPLICATION_HTTP_${response.status}`);
    }

    return value;
  };
  const run = {
    sourceId,
    startedAt: new Date().toISOString(),
    sessionMode: 'fresh-compose-volumes',
    result: 'running',
    stages: [],
  };

  report.runs.push(run);
  let stage = 'startup';

  try {
    await command(['up', '-d', '--no-build']);
    const readyDeadline = Date.now() + 60000;

    while (true) {
      try {
        await api('/health');
        break;
      } catch (error) {
        if (cancelled || Date.now() > readyDeadline) {
          throw error;
        }

        await delay(300);
      }
    }

    await api('/settings', 'PUT', {
      maxSources: 1,
      maxPages: 2,
      splitTargetHeightPx: 4096,
      saveAsCbz: true,
      splitTallImages: true,
    });
    stage = 'search';
    const found = await api(`/catalog/${sourceId}/search`, 'POST', { page: 1, query });

    run.stages.push({ stage, matches: found.items.length });
    assert.ok(found.items[0]);
    stage = 'details';
    const details = await api(`/catalog/${sourceId}/${encodeURIComponent(found.items[0].id)}/details`, 'POST', {});

    run.stages.push({ stage, chapters: details.chapters.length });
    assert.ok(details.chapters[0]);
    stage = 'download';
    const submitted = await api('/downloads', 'POST', {
      sourceId,
      mangaId: details.manga.id,
      chapterIds: [details.chapters[0].id],
    });
    const id = submitted[0].id;
    const deadline = Date.now() + 240000;
    const interventions = new Set();
    let job;
    let prior;

    while (true) {
      const snapshot = await api('/runtime');

      job = snapshot.jobs.find((item) => item.id === id);
      assert.ok(job);

      if (job.status !== prior) {
        process.stdout.write(JSON.stringify({ sourceId, status: job.status }) + '\n');
        prior = job.status;
      }

      for (const intervention of snapshot.interventions.filter((item) => item.sourceId === sourceId && item.browserAvailable)) {
        if (!interventions.has(intervention.id)) {
          interventions.add(intervention.id);
          process.stdout.write(
            JSON.stringify({
              sourceId,
              intervention: base + '/interventions/' + encodeURIComponent(intervention.id),
            }) + '\n',
          );
        }
      }

      if (['COMPLETED', 'COMPLETED_WITH_WARNING'].includes(job.status)) {
        break;
      }

      if (['FAILED', 'CANCELLED'].includes(job.status)) {
        throw new Error(job.errorCode ?? job.status);
      }

      if (Date.now() > deadline) {
        throw new Error('SMOKE_TIMEOUT');
      }

      await delay(500);
    }

    run.stages.push({
      stage,
      sourcePageCount: job.sourcePageCount,
      outputFileCount: job.outputFileCount,
      status: job.status,
      warning: job.warning ?? null,
      interventions: interventions.size,
    });
    stage = 'output';
    const destination = path.join(output, sourceId + '.cbz');

    assert.ok(job.outputPath.startsWith('/downloads/library/') && job.outputPath.endsWith('.cbz'));
    await command(['cp', `application:${job.outputPath}`, destination]);
    const bytes = await readFile(destination);

    assert.equal(bytes.subarray(0, 2).toString(), 'PK');
    run.archive = {
      file: path.basename(destination),
      bytes: bytes.length,
      sha256: createHash('sha256').update(bytes).digest('hex'),
    };
    run.result = 'downloaded-awaiting-independent-inspection';
  } catch (error) {
    run.result = 'blocked';
    run.blockedStage = stage;
    // Public typed codes only: never store source URLs, headers or private runtime results.
    run.errorCode = /^[A-Z_0-9]+$/.test(error.message) ? error.message : 'SMOKE_FAILED';
    process.stdout.write(JSON.stringify({ sourceId, result: run.result, stage, code: run.errorCode }) + '\n');
  } finally {
    assert.match(project, /^manga-happiness-real-[a-f0-9]{12}$/);

    try {
      await command(['down', '--volumes', '--remove-orphans']);
      run.sessionCleanup = { completed: true, containersStopped: true, discardedVolumes: true };
    } catch {
      run.sessionCleanup = { completed: false };
      cancelled = true;
      process.exitCode = 1;
    }

    run.completedAt = new Date().toISOString();
    await save();
  }
}

report.completedAt = new Date().toISOString();
await save();
process.stdout.write('Real integrated smoke report: ' + path.join(output, 'report.json') + '\n');

if (report.runs.some((run) => run.result === 'blocked' || !run.sessionCleanup.completed) || cancelled) {
  process.exitCode = 1;
}
