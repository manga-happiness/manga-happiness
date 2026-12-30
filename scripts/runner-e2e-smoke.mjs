// End-to-end smoke of the internal runner with the production Compose and local fixtures only
// (task 9.1 of the `runner-internal-stdio` change). It never contacts a real site.
//
//   rtk proxy npm run build            # the release tool bundles the built packages
//   docker compose -f docker-compose-build.yml build application   # manga-happiness-application:dev
//   node scripts/runner-e2e-smoke.mjs [--keep]
//
// It prepares `.build/runner-e2e/` (a test Ed25519 key, a good runner release above the bundled
// version and one that exits before its handshake), starts a disposable Compose project from
// infra/compose.yaml + compose.test.yaml + compose.e2e.yaml (the fixture of
// scripts/runner-e2e-fixture.mjs in the application's network namespace) and checks, through the
// application API only: global search, two online readings with a download in parallel, a
// challenge resolved by the second solver, a fake FlareSolverr, the check of a site passed by a fake
// trawl, by a person when it does not pass and later when the site asks to wait, a human intervention whose noVNC desktop answers
// the RFB handshake through the backend bridge, idle shutdown and a new start, restart through the
// API, a release update with automatic rollback and a container restart that keeps the queue, the
// active release and the runner sessions, and a JVM crash during an intervention that ends without
// an untyped error. `--keep` leaves the project running.
// MANGA_E2E_IMAGE selects another application image.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createHash, generateKeyPairSync, randomBytes, sign } from 'node:crypto';
import { mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:net';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { gunzipSync } from 'node:zlib';
import { buildRelease, signedBytes } from './runner-release.mjs';
import { sourceArchive } from './source-archive.mjs';

const root = fileURLToPath(new URL('../', import.meta.url));
const directory = path.join(root, '.build/runner-e2e');
const keep = process.argv.includes('--keep');
const project = `manga-happiness-e2e-${randomBytes(3).toString('hex')}`;
const bundled = JSON.parse(await readFile(path.join(root, 'packages/extractor-runner/package.json'), 'utf8')).version;
const [major, minor, patch] = bundled.split('.').map(Number);
const goodVersion = `${major}.${minor}.${patch + 1}`;
const badVersion = `${major}.${minor}.${patch + 2}`;
const report = [];
const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const log = (step, detail) => {
  const line = { step, at: new Date().toISOString(), ...detail };

  report.push(line);
  console.log(JSON.stringify(line));
};

async function freePort() {
  const server = createServer();

  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const { port } = server.address();

  await new Promise((resolve) => server.close(resolve));

  return port;
}

/** Files of a release archive (regular USTAR entries only, as scripts/source-archive.mjs writes). */
function readArchive(bytes) {
  const tar = gunzipSync(bytes);
  const files = new Map();

  for (let offset = 0; offset + 512 <= tar.length;) {
    const header = tar.subarray(offset, offset + 512);

    if (header.every((byte) => byte === 0)) {
      break;
    }

    const name = header.subarray(0, 100).toString('utf8').replace(/\0.*$/s, '');
    const size = parseInt(header.subarray(124, 136).toString('utf8').replace(/\0.*$/s, '').trim(), 8);

    files.set(name, Buffer.from(tar.subarray(offset + 512, offset + 512 + size)));
    offset += 512 + Math.ceil(size / 512) * 512;
  }

  return files;
}

async function prepare() {
  await rm(directory, { recursive: true, force: true });
  await mkdir(path.join(directory, 'releases'), { recursive: true });
  const { privateKey, publicKey } = generateKeyPairSync('ed25519');
  const keyPath = path.join(directory, 'private-key.pem');

  await writeFile(keyPath, privateKey.export({ type: 'pkcs8', format: 'pem' }));
  await writeFile(path.join(directory, 'public-key.pem'), publicKey.export({ type: 'spki', format: 'pem' }));
  await buildRelease({ out: path.join(directory, 'releases', goodVersion), version: goodVersion, key: keyPath });
  // The bad release is a real build whose runner exits before its handshake, signed like any other.
  const badDirectory = path.join(directory, 'releases', badVersion);
  const unsigned = await buildRelease({ out: badDirectory, version: badVersion });
  const files = readArchive(await readFile(path.join(badDirectory, unsigned.archive)));
  const entry = 'runner/dist/composition/main.js';

  assert.ok(files.has(entry));
  files.set(entry, Buffer.concat([Buffer.from('process.exit(1);\n'), files.get(entry)]));
  const archive = sourceArchive(new Map([...files].sort(([left], [right]) => left.localeCompare(right))));
  const release = { ...unsigned, sha256: createHash('sha256').update(archive).digest('hex'), bytes: archive.byteLength };

  delete release.signature;
  release.signature = sign(null, signedBytes(release), privateKey).toString('base64');
  await writeFile(path.join(badDirectory, release.archive), archive);
  await writeFile(path.join(badDirectory, 'runner-release.json'), JSON.stringify(release, null, 2) + '\n');
  log('prepare', { bundled, goodVersion, badVersion });
}

const httpPort = await freePort();
const fixturePort = await freePort();
const base = `http://127.0.0.1:${httpPort}`;
const fixture = `http://127.0.0.1:${fixturePort}`;
const environment = {
  ...process.env,
  MANGA_HTTP_PORT: String(httpPort),
  MANGA_PUBLIC_URL: base,
  MANGA_SECRETS_KEY: randomBytes(32).toString('base64'),
  MANGA_E2E_DIRECTORY: directory.replaceAll('\\', '/'),
  MANGA_E2E_FIXTURE_PORT: String(fixturePort),
};
const composeFiles = ['-f', 'infra/compose.yaml', '-f', 'infra/compose.test.yaml', '-f', 'infra/compose.e2e.yaml'];

function compose(args, timeout = 180000) {
  return new Promise((resolve, reject) => {
    const child = spawn('docker', ['compose', '-p', project, ...composeFiles, ...args], {
      cwd: root,
      env: environment,
      windowsHide: true,
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    let output = '';
    const timer = setTimeout(() => {
      child.kill();
      reject(new Error(`Compose command timed out: ${args[0]}`));
    }, timeout);

    child.stdout.on('data', (value) => (output += value));
    child.stderr.on('data', (value) => (output += value));
    child.once('error', reject);
    child.once('exit', (code) => {
      clearTimeout(timer);

      if (code === 0) {
        resolve(output);
      } else {
        reject(new Error(`Compose command failed (${args.join(' ')}): ${output.slice(-3000)}`));
      }
    });
  });
}

/** Processes of the application container: user, command (first 90 characters). */
async function processes() {
  const output = await compose(['exec', '-T', 'application', 'ps', '-eo', 'pid,ppid,user:13,args', '--no-headers']);

  return output
    .split('\n')
    .map((line) => line.trim())
    .filter((line) => line && !line.includes(' ps -eo '))
    .map((line) => line.slice(0, 140));
}

let cookie = '';

async function api(route, { method = 'GET', body, allow = [] } = {}) {
  const response = await fetch(base + '/api' + route, {
    method,
    headers: {
      Origin: base,
      ...(cookie ? { Cookie: cookie } : {}),
      ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
    },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    signal: AbortSignal.timeout(120000),
  });
  const text = await response.text();
  const value = text ? JSON.parse(text) : undefined;

  if (!response.ok && !allow.includes(response.status)) {
    throw new Error(`API ${method} ${route} answered ${response.status} ${value?.code ?? ''}`);
  }

  return { status: response.status, value, headers: response.headers };
}

const get = async (route) => (await api(route)).value;
const post = async (route, body = {}) => (await api(route, { method: 'POST', body })).value;
const put = async (route, body) => (await api(route, { method: 'PUT', body })).value;
const control = async (body) =>
  fetch(fixture + '/control', { method: 'POST', body: JSON.stringify(body), headers: { 'content-type': 'application/json' } });
const fixtureStats = async () => (await fetch(fixture + '/control/stats')).json();

async function until(label, check, timeout = 60000, interval = 500) {
  const deadline = Date.now() + timeout;
  let last;

  while (Date.now() < deadline) {
    try {
      last = await check();

      if (last) {
        return last;
      }
    } catch (error) {
      last = error;
    }

    await delay(interval);
  }

  throw new Error(`Timed out: ${label} (${last instanceof Error ? last.message : JSON.stringify(last)?.slice(0, 500)})`);
}

const status = async () => (await get('/settings/runner/status')).process;
const runnerSettings = async (changes) => put('/settings/runner', { ...(await get('/settings/runner')), ...changes });
const ready = (after = 0) =>
  until(
    `runner READY after generation ${after}`,
    async () => {
      const value = await status();

      return value.state === 'READY' && value.generation > after ? value : undefined;
    },
    90000,
  );
const search = (sourceId, query) => post(`/catalog/${sourceId}/search`, { query, page: 1, filters: {}, forceRefresh: true });
/** Every download: the history lists the queue first and then the finished ones, which leave `/downloads`. */
const jobs = async () => (await get('/downloads/history')).jobs;
/**
 * Admits a chapter download. The catalog entries live one minute here, so a search and the work
 * details are refreshed whenever the admission answers that they expired.
 */
const download = (sourceId, workId, chapterId) =>
  until(
    `download admission of ${chapterId}`,
    async () => {
      await search(sourceId, `download ${chapterId}`);
      await api(`/catalog/${sourceId}/${workId}/details`, { method: 'POST', body: {}, allow: [409] });
      const answer = await api('/downloads', {
        method: 'POST',
        body: { sourceId, mangaId: workId, chapterIds: [chapterId] },
        allow: [409],
      });

      return answer.status === 200 ? answer.value[0] : undefined;
    },
    60000,
    1000,
  );

async function desktopBanner(url) {
  return new Promise((resolve, reject) => {
    const socket = new WebSocket(url, { headers: { Cookie: cookie, Origin: base } });
    const timer = setTimeout(() => {
      socket.close();
      reject(new Error('No RFB banner through the desktop relay'));
    }, 30000);

    socket.binaryType = 'arraybuffer';
    socket.onmessage = (event) => {
      clearTimeout(timer);
      socket.close();
      resolve(Buffer.from(event.data).toString('latin1'));
    };
    socket.onerror = () => {
      clearTimeout(timer);
      reject(new Error('Desktop relay WebSocket failed'));
    };
    socket.onclose = (event) => {
      clearTimeout(timer);
      reject(new Error(`Desktop relay closed (${event.code})`));
    };
  });
}

let started = false;
const results = {};

try {
  await prepare();
  started = true;
  await compose(['up', '-d', '--no-build']);
  await until('application health', async () => (await fetch(base + '/api/health')).ok, 120000);
  const password = randomBytes(12).toString('hex');
  const setup = await fetch(base + '/api/setup', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Origin: base },
    body: JSON.stringify({ username: 'admin', password }),
  });

  if (keep) {
    // Only for inspecting a kept, disposable project.
    await writeFile(path.join(directory, 'admin-password.txt'), `${password}\n`);
  }

  assert.equal(setup.status, 200);
  cookie = /manga_session=[^;]+/.exec(setup.headers.get('set-cookie'))[0];
  await until('fixture', async () => (await fetch(fixture + '/control/stats')).ok, 60000);
  await put('/settings/catalog-cache', { searchTtlMinutes: 1, detailsTtlMinutes: 1 });
  const flareSolverr = { service: 'FLARESOLVERR', scopes: ['CHALLENGES', 'PAGES'] };
  const checks = { service: 'TRAWL', scopes: ['SITE_CHECKS'] };

  await runnerSettings({
    // Nothing answers at the first address, so every resolution also proves the change to the next solver.
    solvers: [
      { name: 'Offline', url: 'http://127.0.0.1:9', enabled: true, timeoutSeconds: 60, ...flareSolverr },
      { name: 'Fake FlareSolverr', url: 'http://127.0.0.1:18100', enabled: true, timeoutSeconds: 60, ...flareSolverr },
      { name: 'Offline trawl', url: 'http://127.0.0.2:9', enabled: true, timeoutSeconds: 60, ...checks },
      { name: 'Fake trawl', url: 'http://localhost:18100', enabled: true, timeoutSeconds: 60, ...checks },
    ],
    workers: 2,
    updatePolicy: 'NOTIFY',
  });
  const repository = await post('/source-repositories', { url: 'http://127.0.0.1:18100/repo/index.json' });
  const offers = await until(
    'two offers',
    async () => {
      await post(`/source-repositories/${repository.id}/refresh`);
      const list = await get('/source-catalog');

      return list.length === 2 ? list : undefined;
    },
    60000,
    1000,
  );

  for (const offer of offers) {
    await post('/source-installations', {
      operationId: `install-${offer.sourceId}`,
      offerId: offer.id,
      catalogRevision: offer.catalogRevision,
    });
  }

  const sources = await until('two installed sources', async () => {
    const list = await get('/sources');

    if (list.length === 2) {
      return list;
    }

    const operations = await get('/source-operations');

    return operations.some((operation) => operation.status === 'FAILED')
      ? Promise.reject(new Error(JSON.stringify(operations)))
      : undefined;
  });

  log('setup', { sources: sources.map((source) => source.id), runner: await status() });

  // 1. Global search ("all sources"): the same text on every installed source at once.
  const global = await Promise.all(sources.map(async (source) => ({ sourceId: source.id, result: await search(source.id, 'global e2e') })));

  for (const { result } of global) {
    assert.ok(result.items.length >= 1);
  }

  results.globalSearch = global.map(({ sourceId, result }) => ({ sourceId, titles: result.items.map((item) => item.title) }));
  log('1-global-search', { results: results.globalSearch });

  // 2. Two online readings of the same source with a download streaming in parallel.
  const details = await post('/catalog/e2e.alpha/alpha-work/details', {});
  const mangaId = details.manga?.id ?? 'alpha-work';
  const longDownload = await download('e2e.alpha', mangaId, 'long-1');

  await until('download streaming', async () => (await fixtureStats()).active['long-1'] > 0, 60000, 200);
  // Online reading needs the work in the (short-lived, 1 minute here) catalog, as after a search.
  await search('e2e.alpha', 'reading e2e');
  await post('/catalog/e2e.alpha/alpha-work/details', {});
  const readingStart = Date.now();
  const readings = await Promise.all(
    [1, 2].map(async (reader) => {
      const chapter = (await api(`/reader/chapters?sourceId=e2e.alpha&mangaId=${mangaId}&chapterId=read-1`)).value;
      const images = [];

      for (const image of chapter.images) {
        const response = await fetch(`${base}/api/reader/readings/${chapter.readingId}/images/${image.index}`, {
          headers: { Cookie: cookie },
        });
        const bytes = Buffer.from(await response.arrayBuffer());
        const stats = await fixtureStats();

        assert.equal(response.status, 200);
        images.push({
          index: image.index,
          bytes: bytes.length,
          at: Date.now() - readingStart,
          downloadStreams: stats.active['long-1'] ?? 0,
        });
      }

      return { reader, origin: chapter.origin, readingId: chapter.readingId.slice(0, 6) + '...', images };
    }),
  );
  const whileDownloading = readings.flatMap((reading) => reading.images).filter((image) => image.downloadStreams > 0).length;
  const downloadJob = await until(
    'download completed',
    async () => {
      const job = (await jobs()).find((candidate) => candidate.id === longDownload.id);

      assert.notEqual(job.status, 'FAILED', job.errorCode);

      return job.status.startsWith('COMPLETED') ? job : undefined;
    },
    180000,
    1000,
  );
  const imageStats = (await fixtureStats()).images;
  const readSpan = imageStats.filter((entry) => entry.chapter === 'read-1');
  const longSpan = imageStats.filter((entry) => entry.chapter === 'long-1');

  assert.equal(readSpan.length, 8);
  assert.ok(readSpan.every((entry) => entry.completed));
  assert.ok(whileDownloading >= 2, 'reader images arrived while the download streamed');
  results.parallel = {
    readings: readings.map((reading) => ({ ...reading, images: reading.images.length })),
    readerImagesWhileDownloadStreamed: whileDownloading,
    readerImages: readSpan.length,
    downloadImages: longSpan.length,
    download: { status: downloadJob.status, pages: downloadJob.completedPages },
    downloadWindowMs: [Math.min(...longSpan.map((entry) => entry.start)), Math.max(...longSpan.map((entry) => entry.end))].map(
      (value) => value - readingStart,
    ),
    readerWindowMs: [Math.min(...readSpan.map((entry) => entry.start)), Math.max(...readSpan.map((entry) => entry.end))].map(
      (value) => value - readingStart,
    ),
  };
  log('2-readings-with-download', results.parallel);

  // 3. A challenge resolved by the second solver (fake FlareSolverr): the search succeeds with its cookie.
  const before = (await fixtureStats()).solver.length;
  const challenged = await search('e2e.alpha', 'challenge e2e');
  const solverCalls = (await fixtureStats()).solver.slice(before);

  assert.ok(challenged.items.length >= 1);
  assert.ok(solverCalls.some((call) => call.url.includes('q=challenge')));
  results.challenge = { items: challenged.items.map((item) => item.title), solverCalls: solverCalls.length };
  log('3-challenge-solved', results.challenge);

  // 3b. The check a site asks for itself, in the browser of the second trawl because the first is offline.
  await search('e2e.alpha', 'checks e2e');
  await post('/catalog/e2e.alpha/alpha-work/details', {});
  const finished = (job, name) =>
    until(
      name,
      async () => {
        const current = (await jobs()).find((candidate) => candidate.id === job.id);

        assert.notEqual(current.status, 'FAILED', current.errorCode);

        return current.status.startsWith('COMPLETED') ? current : undefined;
      },
      120000,
      1000,
    );
  const openInterventions = async () =>
    // The criterion of a source is checked all the time its browser is open.
    (await get('/downloads')).interventions.filter(
      (item) => item.browserAvailable && ['WAITING_FOR_HUMAN', 'VALIDATING'].includes(item.state),
    );
  const passed = await finished(await download('e2e.alpha', mangaId, 'check-1'), 'download whose check passed without a person');

  assert.deepEqual(
    (await fixtureStats()).trawl.map((call) => call.chapter),
    ['check-1'],
  );
  assert.equal((await fixtureStats()).humanPageLoads, 0);

  // One the solver does not pass: it is tried once, and a person goes on with it.
  const refused = await download('e2e.alpha', mangaId, 'check-2');
  const [asked] = await until(
    'person called for the check that did not pass',
    async () => {
      const open = await openInterventions();

      return open.length ? open : undefined;
    },
    120000,
    1000,
  );

  assert.equal(asked.reason, 'READER_VERIFICATION_REQUIRED');
  await control({ humanAccept: true });
  const byPerson = await finished(refused, 'download whose check a person passed');

  await control({ humanAccept: false });

  // A wait of the site postpones the chapter, asks nobody and ends by itself.
  const postponed = await download('e2e.alpha', mangaId, 'check-3');
  const waiting = await until('download waiting for its site', async () =>
    (await jobs()).find((job) => job.id === postponed.id && job.errorCode === 'SOURCE_LIMITED'),
  );

  assert.equal(waiting.status, 'QUEUED');
  assert.ok(waiting.waitsUntil > Date.now(), 'the time the site gave is shown');
  assert.deepEqual(await openInterventions(), []);
  const afterWait = await finished(waiting, 'download after the wait of its site');
  const checkStats = await fixtureStats();

  assert.deepEqual(
    checkStats.trawl.map((call) => call.chapter),
    ['check-1', 'check-2', 'check-3'],
  );
  assert.equal(checkStats.trawlSessions, 0, 'no browser session is left in trawl');
  assert.equal(checkStats.reusedAddresses, 0, 'no address of a page is used twice');
  assert.ok(
    [passed, byPerson, afterWait].every((job) => job.completedPages === 12),
    'every page of the chapters came from a single check each',
  );
  results.siteChecks = { passed: passed.status, byPerson: byPerson.status, afterWait: afterWait.status, trawl: checkStats.trawl.length };
  log('3b-site-checks', results.siteChecks);

  // 4. Human intervention: the solver cannot pass this verification; the admin opens the desktop.
  await search('e2e.alpha', 'human e2e');
  await post('/catalog/e2e.alpha/alpha-work/details', {});
  const human = await download('e2e.alpha', mangaId, 'human-1');
  const intervention = await until(
    'intervention waiting for a human with a browser',
    async () =>
      (await get('/downloads')).interventions.find(
        (item) => item.sourceId === 'e2e.alpha' && item.browserAvailable && item.state === 'WAITING_FOR_HUMAN',
      ),
    120000,
    1000,
  );
  const duringIntervention = await processes();
  const access = await post(`/interventions/${encodeURIComponent(intervention.id)}/access`);
  const ticket = /[A-Za-z0-9_-]{48}/.exec(access.url)?.[0];

  assert.ok(ticket, 'ticket in the access URL');
  const banner = await desktopBanner(
    `${base.replace('http', 'ws')}/api/interventions/${encodeURIComponent(intervention.id)}/desktop?ticket=${ticket}`,
  );

  assert.match(banner, /^RFB 003\.00\d\n$/);
  await control({ humanAccept: true });
  const humanJob = await until(
    'human verification download completed',
    async () => {
      const job = (await jobs()).find((candidate) => candidate.id === human.id);

      assert.notEqual(job.status, 'FAILED', job.errorCode);

      return job.status.startsWith('COMPLETED') ? job : undefined;
    },
    180000,
    1000,
  );
  const afterHuman = await fixtureStats();

  results.intervention = {
    state: intervention.state,
    reason: intervention.reason,
    banner: banner.trim(),
    solverCallsForHuman: afterHuman.solver.filter((call) => call.url.includes('/human-1/')).length,
    humanPageLoads: afterHuman.humanPageLoads,
    humanAuthorized: afterHuman.humanAuthorized,
    job: humanJob.status,
    displayProcesses: duringIntervention.filter((line) => /Xvfb|x11vnc|chrom|solver/.test(line)),
  };
  log('4-novnc-intervention', results.intervention);

  // 5. Idle shutdown after one minute without leases, then a new start on the next need.
  const beforeIdle = await status();

  await runnerSettings({ idleMinutes: 1, solverIdleMinutes: 1 });
  const stopped = await until(
    'runner STOPPED by idleness',
    async () => {
      const value = await status();

      return value.state === 'STOPPED' ? value : undefined;
    },
    6 * 60000,
    5000,
  );
  const idleProcesses = await processes();

  assert.ok(!idleProcesses.some((line) => line.includes('composition/main.js')), 'no runner or solver process when stopped');
  await search('e2e.beta', 'after idle');
  const restartedByNeed = await ready(beforeIdle.generation);

  results.idle = {
    before: { generation: beforeIdle.generation, state: beforeIdle.state },
    stopped: { state: stopped.state, lastEnd: stopped.lastEnd },
    processesWhenStopped: idleProcesses,
    after: { generation: restartedByNeed.generation, state: restartedByNeed.state },
  };
  log('5-idle-and-new-start', results.idle);
  await runnerSettings({ idleMinutes: 10 });

  // 6. Restart through the API (the "Reiniciar" action of the Runner tab).
  const impact = await get('/settings/runner/restart');
  const beforeRestart = await status();
  const restart = await post('/settings/runner/restart');
  const afterRestart = await until(
    'new generation after restart',
    async () => {
      await get('/sources');
      const value = await status();

      return value.state === 'READY' && value.generation > beforeRestart.generation ? value : undefined;
    },
    90000,
    1000,
  );

  results.restart = { impact, answer: restart, before: beforeRestart.generation, after: afterRestart.generation };
  log('6-restart', results.restart);

  // 7. Release update with rollback.
  await control({ releases: [goodVersion] });
  const checked = await post('/settings/runner/releases/check');
  const goodOffer = checked.offers.find((offer) => offer.version === goodVersion);

  assert.ok(goodOffer?.eligible, `release ${goodVersion} eligible`);
  assert.equal(checked.update, goodVersion);
  const installed = await post('/settings/runner/releases/install', { version: goodVersion });
  const beforeUpdate = await status();

  await post('/settings/runner/restart');
  const updated = await until(
    `runner ${goodVersion} running`,
    async () => {
      await get('/sources');
      const value = await status();

      return value.state === 'READY' && value.version === goodVersion && value.generation > beforeUpdate.generation ? value : undefined;
    },
    120000,
    1000,
  );

  assert.ok((await search('e2e.alpha', 'release e2e')).items.length >= 1);
  await control({ releases: [goodVersion, badVersion] });
  const checkedBad = await post('/settings/runner/releases/check');

  assert.equal(checkedBad.update, badVersion);
  await post('/settings/runner/releases/install', { version: badVersion });
  await post('/settings/runner/restart');
  const states = [];
  const rolledBack = await until(
    'rollback to the previous good release',
    async () => {
      await get('/sources');
      const value = await get('/settings/runner/status');

      states.push(`${value.process.state}:${value.process.version ?? '-'}:${value.process.failure ?? '-'}`);

      return value.process.state === 'READY' &&
        value.process.version === goodVersion &&
        value.releases.rejected.some((release) => release.version === badVersion)
        ? value
        : undefined;
    },
    5 * 60000,
    2000,
  );

  results.releases = {
    check: { update: checked.update, offers: checked.offers },
    installed: { activeVersion: installed.activeVersion },
    running: { version: updated.version, release: updated.release, generation: updated.generation },
    badCheck: { update: checkedBad.update },
    observedStates: [...new Set(states)],
    afterRollback: {
      process: rolledBack.process,
      activeVersion: rolledBack.releases.activeVersion,
      rejected: rolledBack.releases.rejected,
    },
  };
  assert.ok((await search('e2e.alpha', 'after rollback')).items.length >= 1);
  log('7-release-update-and-rollback', results.releases);

  // 8. Restarting the container keeps the queue, the active release and the runner sessions of
  // the runtime volume: the challenged search passes again without asking the solver.
  const jobsBefore = (await jobs()).map((job) => [job.id, job.status]).sort();

  await compose(['restart', '-t', '30', 'application']);
  // The fixture lives in the application's network namespace, which the restart replaced.
  await compose(['up', '-d', '--no-build', '--force-recreate', 'fixture']);
  await until('application health after restart', async () => (await fetch(base + '/api/health')).ok, 120000);
  await until('fixture after restart', async () => (await fetch(fixture + '/control/stats')).ok, 60000);
  const jobsAfter = (await jobs()).map((job) => [job.id, job.status]).sort();
  const preserved = await search('e2e.alpha', 'challenge after restart');
  const restartedRunner = await status();
  const solverAfterRestart = (await fixtureStats()).solver.length;

  assert.deepEqual(jobsAfter, jobsBefore);
  assert.ok(preserved.items.length >= 1);
  assert.equal(solverAfterRestart, 0);
  assert.equal(restartedRunner.version, goodVersion);
  results.containerRestart = {
    jobs: jobsAfter,
    challengeWithoutSolver: preserved.items.length,
    solverCalls: solverAfterRestart,
    runner: { state: restartedRunner.state, version: restartedRunner.version, generation: restartedRunner.generation },
  };
  log('8-container-restart', results.containerRestart);

  // 9. The JVM dies while a person is solving an intervention (on beta, whose session has not
  // passed the human check of step 4). The lost intervention never turns
  // into an untyped INTERNAL_ERROR: the job either starts a new attempt by itself or fails as
  // BROWSER_LOST, and Retry then completes it once the verification passes.
  await control({ humanAccept: false });
  const crashedDetails = await until(
    'details before the crash',
    async () => {
      await search('e2e.beta', 'crash e2e');
      const answer = await api('/catalog/e2e.beta/beta-work/details', { method: 'POST', body: {}, allow: [409] });

      return answer.status === 200 ? answer.value : undefined;
    },
    60000,
    1000,
  );
  const crashed = await download('e2e.beta', crashedDetails.manga?.id ?? 'beta-work', 'human-1');

  await until(
    'intervention before the crash',
    async () =>
      (await get('/downloads')).interventions.find(
        (item) => item.sourceId === 'e2e.beta' && item.browserAvailable && item.state === 'WAITING_FOR_HUMAN',
      ),
    120000,
    1000,
  );
  const java = (await compose(['exec', '-T', 'application', 'pgrep', '-o', '-x', 'java'])).trim();

  await compose(['exec', '-T', 'application', 'kill', '-9', java]).catch(() => {});
  await delay(5000);
  await compose(['up', '-d', '--no-build', '--force-recreate', 'fixture']);
  await until(
    'application health after the crash',
    async () => (await fetch(base + '/api/health').catch(() => ({ ok: false }))).ok,
    180000,
  );
  await until('fixture after the crash', async () => (await fetch(fixture + '/control/stats').catch(() => ({ ok: false }))).ok, 60000);
  await control({ humanAccept: true });
  let retried = false;
  let last;
  const recovered = await until(
    'job after the crash',
    async () => {
      const job = (await jobs()).find((candidate) => candidate.id === crashed.id);

      last = { status: job.status, errorCode: job.errorCode, interventionId: job.interventionId, retried };

      assert.notEqual(job.errorCode, 'INTERNAL_ERROR');

      if (job.status === 'FAILED' && !retried) {
        assert.equal(job.errorCode, 'BROWSER_LOST');
        await post(`/downloads/${encodeURIComponent(crashed.id)}/retry`);
        retried = true;

        return undefined;
      }

      return job.status.startsWith('COMPLETED') ? job : undefined;
    },
    240000,
    2000,
  ).catch(async (error) => {
    const downloads = await get('/downloads');

    log('9-crash-diagnostics', {
      last,
      interventions: downloads.interventions,
      runtime: await get('/runtime').catch(() => null),
      runner: await status(),
    });

    throw error;
  });

  results.crashDuringIntervention = { job: recovered.status, retried };
  log('9-crash-during-intervention', results.crashDuringIntervention);
  await writeFile(path.join(directory, 'report.json'), JSON.stringify(report, null, 2) + '\n');
  console.log('Runner end-to-end smoke passed');
} catch (error) {
  process.exitCode = 1;
  console.error(error);

  if (started) {
    try {
      console.error((await compose(['logs', '--tail', '200', 'application'])).slice(-12000));
    } catch {
      /* Logs are diagnostics only. */
    }
  }
} finally {
  if (started && !keep) {
    await compose(['down', '-v', '--remove-orphans']).catch((error) => console.error(error.message));
  } else if (started) {
    console.log(`Kept Compose project ${project} (${base}, fixture ${fixture})`);
  }
}
