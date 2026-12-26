import assert from 'node:assert/strict';
import { execFile, spawn } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';
import { packageManifest, tarFixture } from '../packages/extractor-runner/test/package-fixtures.ts';

const root = fileURLToPath(new URL('../', import.meta.url));
const exec = promisify(execFile);
const project = `manga-memory-${randomBytes(4).toString('hex')}`;
const temporary = await mkdtemp(path.join(tmpdir(), 'manga-memory-'));
const listener = createServer();

await new Promise((resolve) => listener.listen(0, '127.0.0.1', resolve));
const port = listener.address().port;

await new Promise((resolve) => listener.close(resolve));
const base = `http://127.0.0.1:${port}`;
// Heap bounds and extra JVM options of the backend under test, as the Compose variables take them.
const jvm = {
  MANGA_JVM_XMS: process.env.MANGA_MEMORY_TEST_JVM_XMS,
  MANGA_JVM_XMX: process.env.MANGA_MEMORY_TEST_JVM_XMX,
  MANGA_JAVA_EXTRA_OPTIONS: process.env.MANGA_MEMORY_TEST_JAVA_EXTRA_OPTIONS,
};
const applicationImage = process.env.MANGA_MEMORY_TEST_APPLICATION_IMAGE ?? 'manga-happiness-application:dev';
const environment = {
  ...process.env,
  MANGA_HTTP_PORT: String(port),
  MANGA_PUBLIC_URL: base,
  MANGA_SECRETS_KEY: randomBytes(32).toString('base64'),
};

environment.MANGA_LISTEN_ADDRESS = '127.0.0.1';

for (const [name, value] of Object.entries(jvm)) if (value) environment[name] = value;

const override = path.join(temporary, 'compose.json');
const composeArgs = ['compose', '-p', project, '-f', 'infra/compose.yaml', '-f', override];
const docker = async (...args) =>
  (await exec('docker', args, { cwd: root, env: environment, timeout: 120_000, windowsHide: true })).stdout.trim();
const compose = (...args) => docker(...composeArgs, ...args);
const sourceId = 'test.memory';
const mangaId = 'long-pages';
const password = randomBytes(20).toString('hex');
let cookie;

async function api(route, method = 'GET', body) {
  const headers = {};

  if (cookie) headers.cookie = cookie;
  if (body !== undefined) headers['content-type'] = 'application/json';
  const response = await fetch(base + '/api' + route, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
    signal: AbortSignal.timeout(10_000),
  });
  const incoming = response.headers.get('set-cookie');

  if (incoming) cookie = incoming.split(';', 1)[0];
  if (!response.ok) throw new Error(`${method} ${route} returned ${response.status} ${await response.text()}`);
  if (response.status === 204) return;

  return response.json();
}

/** Signs an account in without touching the administrator cookie; resolves with the elapsed milliseconds. */
async function login(username, secret) {
  const started = performance.now();
  const response = await fetch(base + '/api/auth/login', {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ username, password: secret }),
    signal: AbortSignal.timeout(30_000),
  });

  assert.equal(response.status, 200, `login of ${username} returned ${response.status}`);
  await response.arrayBuffer();

  return performance.now() - started;
}

async function waitFor(operation, label, timeout = 60_000) {
  const deadline = Date.now() + timeout;

  while (Date.now() < deadline) {
    const result = await operation();

    if (result) return result;
    await delay(200);
  }

  throw new Error(`Timed out waiting for ${label}`);
}

async function startApplication() {
  let failure;

  try {
    await waitFor(async () => {
      try {
        return await api('/setup');
      } catch (error) {
        failure = error;

        return null;
      }
    }, 'application startup');
  } catch (error) {
    throw new Error(`${error.message}. Last API error: ${failure}`, { cause: error });
  }
}

async function fixtures() {
  const generator = `
from PIL import Image, ImageDraw, __version__
from pathlib import Path
import sys
folder = Path(sys.argv[1])
print(__version__)
im = Image.new('RGB', (1050, 15000))
draw = ImageDraw.Draw(im)
for y in range(0, im.height, 20):
    for x in range(0, im.width, 25):
        draw.rectangle((x, y, x+24, y+19), fill=((x+y)%256, (x*3+y//5)%256, (y*3+x//7)%256))
for extension in ('jpg', 'png', 'webp'):
    page = im
    if extension == 'png':
        page = im.convert('RGBA')
        draw_alpha = ImageDraw.Draw(page)
        for top in range(0, page.height, 3750):
            draw_alpha.rectangle((0, top, 127, top+127), fill=(200, 100, 0, 0))
    if extension == 'jpg':
        orientation = Image.Exif()
        orientation[274] = 6
        page.save(folder / 'long.jpg', exif=orientation)
    else:
        page.save(folder / ('long.' + extension))
im.crop((0, 0, 1050, 3000)).save(folder / 'read.jpg', quality=95)
png = bytearray((folder / 'long.png').read_bytes())
idat = png.index(b'IDAT')
png[idat+4:idat+6] = b'\\x00\\x00'
(folder / 'broken.png').write_bytes(png)
`;
  const { stdout } = await exec('python', ['-c', generator, temporary], { windowsHide: true });
  const manifest = { ...packageManifest, id: sourceId, name: 'Controlled memory fixture' };
  const module = `
import { defineSource, readImageResponse } from '@manga-happiness/extractor-sdk';
export const manifest = ${JSON.stringify(manifest)};
const base = 'http://127.0.0.1:18083';
const manga = { sourceId: manifest.id, id: '${mangaId}', title: 'Long pages', url: base + '/manga', metadata: {} };
const chapters = ['read', 'convert', 'broken', 'cancel'].map((id, index) => ({ sourceId: manifest.id, mangaId: manga.id, id, name: id, number: String(index + 1), url: base + '/' + id, metadata: {} }));
export const createSource = defineSource(manifest, (context) => ({
  async getSearchManga() { return { items: [manga], page: 1, hasNextPage: false }; },
  async getMangaUpdate() { return { manga, chapters }; },
  async getPageList(chapter) {
    const files = {
      read: ['read.jpg'],
      convert: ['long.jpg', 'long.png', 'long.webp'],
      broken: ['broken.png'],
      cancel: Array(12).fill('long.webp'),
    }[chapter.id];
    return files.map((file, index) => ({ sourceId: manifest.id, chapterId: chapter.id, id: chapter.id + ':' + index, index, url: base + '/' + file, metadata: {} }));
  },
  async getImage(page, options) {
    const response = await context.http.request({ url: page.url, signal: options?.signal });
    return readImageResponse(response, page.url);
  },
}));
export const sources = { [manifest.id]: { manifest, createSource } };
`;
  const archive = tarFixture([
    { name: 'sources.json', data: JSON.stringify({ sources: [manifest] }) },
    { name: 'index.mjs', data: module },
  ]);

  await writeFile(path.join(temporary, 'fixture.tar.gz'), archive);
  await writeFile(
    path.join(temporary, 'index.json'),
    JSON.stringify({
      indexVersion: 1,
      name: 'Controlled memory packages',
      sources: [
        {
          manifest,
          package: {
            packageVersion: 1,
            url: 'http://127.0.0.1:18083/fixture.tar.gz',
            bytes: archive.length,
            sha256: createHash('sha256').update(archive).digest('hex'),
          },
        },
      ],
    }),
  );

  return stdout.trim();
}

const fileServer = `
const { createServer } = require('node:http');
const { createReadStream, statSync } = require('node:fs');
const types = { json: 'application/json', gz: 'application/gzip', jpg: 'image/jpeg', png: 'image/png', webp: 'image/webp' };
createServer((request, response) => {
  if (!/^\\/(index\\.json|fixture\\.tar\\.gz|read\\.jpg|broken\\.png|long\\.(jpg|png|webp))$/.test(request.url)) return response.writeHead(404).end();
  const file = '/fixtures' + request.url;
  response.writeHead(200, { 'content-type': types[file.split('.').pop()], 'content-length': statSync(file).size });
  createReadStream(file).pipe(response);
}).listen(18083, '127.0.0.1');
`;

// The runner and its solver run inside the application container, so one file server in its
// network namespace serves both the backend (repository) and the runner (images).
async function serveFixtures(container) {
  await docker(
    'run',
    '--detach',
    '--rm',
    '--name',
    `${project}-files`,
    '--network',
    `container:${container}`,
    '--volume',
    `${temporary}:/fixtures:ro`,
    '--entrypoint',
    'node',
    applicationImage,
    '-e',
    fileServer,
  );
}

async function beginDownload(chapterId) {
  await api('/downloads', 'POST', { sourceId, mangaId, chapterIds: [chapterId] });
}

async function downloadState(chapterId) {
  const { jobs } = await api('/downloads');

  return jobs.find((candidate) => candidate.chapterId === chapterId);
}

function isComplete(job) {
  if (job && ['COMPLETED_WITH_WARNING', 'FAILED', 'CANCELLED'].includes(job.status)) {
    throw new Error(`Unexpected download result: ${JSON.stringify(job)}`);
  }

  return job?.status === 'COMPLETED';
}

function chapter(chapterId) {
  const query = new URLSearchParams({ sourceId, mangaId, chapterId });

  return api('/reader/chapters?' + query);
}

async function readPage(readingId, index = 0, output) {
  const started = performance.now();
  const response = await fetch(base + `/api/reader/readings/${readingId}/images/${index}`, {
    headers: { cookie },
    signal: AbortSignal.timeout(10_000),
  });

  assert.equal(response.status, 200);
  assert.equal(response.headers.get('content-type'), 'image/jpeg');
  const bytes = await response.arrayBuffer();

  assert.ok(bytes.byteLength > 128);

  if (output) await writeFile(output, Buffer.from(bytes));

  return performance.now() - started;
}

function memorySampler(container) {
  const samples = [];
  const command = `
while read -r time rest < /proc/uptime && read -r bytes < /sys/fs/cgroup/memory.current; do
  while read -r key value; do
    if [ "$key" = inactive_file ]; then
      printf '%s %s %s\\n' "$time" "$bytes" "$((bytes - value))" || exit
      break
    fi
  done < /sys/fs/cgroup/memory.stat
  sleep 0.1
done`;
  const child = spawn('docker', ['exec', container, 'sh', '-c', command], { windowsHide: true, stdio: ['ignore', 'pipe', 'inherit'] });
  let pending = '';

  child.stdout.setEncoding('utf8');
  child.stdout.on('data', (chunk) => {
    pending += chunk;
    const lines = pending.split('\n');

    pending = lines.pop();

    for (const line of lines) {
      const [time, bytes, workingSet] = line.split(' ').map(Number);

      samples.push({ time, bytes, workingSet });
    }
  });

  return { samples, stop: () => child.kill() };
}

/** Peak of the application container, which also holds the runner and solver processes. */
function memorySummary(samples, key) {
  assert.ok(samples.length > 0, 'Memory samples missing');
  const mib = (bytes) => Math.round(bytes / 1024 / 1024);

  return { totalMiB: mib(Math.max(...samples.map((sample) => sample[key]))) };
}

function summarize(samples) {
  return { charged: memorySummary(samples, 'bytes'), workingSet: memorySummary(samples, 'workingSet') };
}

const samplers = [];

try {
  const pillow = await fixtures();

  await writeFile(
    override,
    JSON.stringify({
      services: {
        application: {
          image: applicationImage,
          environment: { MANGA_ALLOW_LOCAL_DISTRIBUTION: 'true' },
        },
        flaresolverr: { profiles: ['unused'] },
      },
    }),
  );
  await compose('up', '-d', '--no-build');
  const application = await compose('ps', '-q', 'application');
  const runtimeOptions = await docker(
    'exec',
    application,
    'sh',
    '-c',
    'tr "\\000" "\\n" < /proc/1/environ | sed -n "s/^JAVA_TOOL_OPTIONS=//p"',
  );

  await serveFixtures(application);
  await startApplication();
  await api('/setup', 'POST', { username: 'fixture-admin', password });
  const accounts = ['reader-a', 'reader-b', 'reader-c', 'reader-d'];

  for (const username of accounts) await api('/users', 'POST', { username, password, role: 'reader' });

  const repository = await api('/source-repositories', 'POST', { url: 'http://127.0.0.1:18083/index.json' });

  await api(`/source-repositories/${repository.id}/refresh`, 'POST');
  const offer = await waitFor(async () => (await api('/source-catalog')).find((item) => item.sourceId === sourceId), 'fixture offer');

  await api('/source-installations', 'POST', { operationId: 'memory-install', offerId: offer.id, catalogRevision: offer.catalogRevision });
  await waitFor(async () => (await api('/sources')).some((item) => item.id === sourceId), 'source installation');
  await api(`/catalog/${sourceId}/search`, 'POST', { page: 1, query: 'Long pages' });
  await api(`/catalog/${sourceId}/${mangaId}/details`, 'POST', {});
  await beginDownload('read');
  await waitFor(async () => isComplete(await downloadState('read')), 'local reader fixture');
  const existing = await chapter('read');

  await readPage(existing.readingId);

  const memory = memorySampler(application);

  samplers.push(memory);
  await delay(3000);
  const idle = summarize(memory.samples.splice(0));
  const readTimes = [];
  const loginTimes = [];
  const started = performance.now();
  let processingStart;
  let finished = false;
  let readingError;
  let loginError;
  // Accounts sign in four at a time while the chapter converts, so the password hash runs under load.
  const logins = (async () => {
    while (!finished) {
      const times = await Promise.all(accounts.map((username) => login(username, password)));

      if (processingStart !== undefined && !finished) loginTimes.push(...times);
      await delay(100);
    }
  })().catch((error) => {
    loginError = error;
  });
  const reading = (async () => {
    while (!finished) {
      const readStarted = performance.now();
      const duration = await readPage(existing.readingId);

      if (processingStart !== undefined && readStarted >= processingStart && !finished) readTimes.push(duration);
      await delay(30);
    }
  })().catch((error) => {
    readingError = error;
  });

  try {
    await beginDownload('convert');
    await waitFor(
      async () => {
        if (readingError) throw readingError;
        if (loginError) throw loginError;

        const job = await downloadState('convert');

        if (job?.status === 'PROCESSING') processingStart ??= performance.now();

        return isComplete(job);
      },
      'long-page conversion',
      120_000,
    );
  } finally {
    finished = true;
    await reading;
    await logins;
  }

  if (readingError) throw readingError;
  if (loginError) throw loginError;

  const elapsed = performance.now() - started;

  assert.ok(processingStart !== undefined, 'Processing was not observed');
  assert.ok(readTimes.length > 5, 'Insufficient concurrent page reads');
  assert.ok(loginTimes.length >= accounts.length, 'Insufficient concurrent logins');
  const peak = summarize(memory.samples);
  const converted = await chapter('convert');

  assert.equal(converted.images.length, 12);
  assert.equal(converted.origin, 'downloaded');
  assert.equal(existing.origin, 'downloaded');
  const first = converted.images[0];

  assert.deepEqual(
    converted.images.map(({ sourcePage, part }) => [sourcePage, part]),
    Array.from({ length: 12 }, (_, index) => [first.sourcePage + Math.floor(index / 4), first.part + (index % 4)]),
  );
  assert.deepEqual(
    converted.images.map(({ width, height }) => [width, height]),
    Array.from({ length: 12 }, () => [1050, 3750]),
  );

  for (const index of converted.images.keys()) {
    await readPage(converted.readingId, index, path.join(temporary, `part-${index}.jpg`));
  }

  const checkPixels = `
from PIL import Image, ImageChops, ImageStat
from pathlib import Path
import json
import sys
folder = Path(sys.argv[1])
errors = {}
for page, extension in enumerate(('jpg', 'png', 'webp')):
    with Image.open(folder / ('long.' + extension)) as original:
        for part in range(4):
            top = part * 3750
            region = original.crop((0, top, 1050, top + 3750)).convert('RGBA')
            white = Image.new('RGBA', region.size, 'white')
            expected = Image.alpha_composite(white, region).convert('RGB')
            with Image.open(folder / f'part-{page * 4 + part}.jpg') as actual:
                assert actual.getexif().get(274, 1) == 1, (extension, part)
                error = max(ImageStat.Stat(ImageChops.difference(expected, actual)).mean)
                errors[extension] = max(error, errors.get(extension, 0))
                if extension == 'png':
                    assert min(actual.getpixel((32, 32))) >= 250, (part, actual.getpixel((32, 32)))
print(json.dumps(errors))
`;

  const { stdout: pixels } = await exec('python', ['-c', checkPixels, temporary], { windowsHide: true });
  const pixelError = JSON.parse(pixels);

  for (const [format, error] of Object.entries(pixelError)) {
    assert.ok(error < 8, `${format} mean pixel error was ${error}`);
  }

  const gcLogs = await compose('logs', 'application');

  assert.ok(gcLogs.includes(`Picked up JAVA_TOOL_OPTIONS: ${runtimeOptions}`));

  if (jvm.MANGA_JVM_XMX) assert.ok(runtimeOptions.includes(`-Xmx${jvm.MANGA_JVM_XMX} `), runtimeOptions);
  if (jvm.MANGA_JVM_XMS) assert.ok(runtimeOptions.includes(`-Xms${jvm.MANGA_JVM_XMS} `), runtimeOptions);
  if (jvm.MANGA_JAVA_EXTRA_OPTIONS) assert.ok(runtimeOptions.endsWith(jvm.MANGA_JAVA_EXTRA_OPTIONS), runtimeOptions);
  loginTimes.sort((a, b) => a - b);
  const collections = gcLogs.split('\n').filter((line) => /GC\(\d+\).*Pause/.test(line));

  readTimes.sort((a, b) => a - b);
  console.log(
    JSON.stringify({
      pillow,
      applicationImage,
      runtimeOptions,
      idle,
      peak,
      chapterMs: Math.round(elapsed),
      processingMs: Math.round(started + elapsed - processingStart),
      reads: readTimes.length,
      readP95Ms: Math.round(readTimes[Math.ceil(readTimes.length * 0.95) - 1]),
      logins: loginTimes.length,
      loginP95Ms: Math.round(loginTimes[Math.ceil(loginTimes.length * 0.95) - 1]),
      convertedPages: converted.images.length,
      pixelError,
      gc: {
        pauses: collections.length,
        fullPauses: collections.filter((line) => line.includes('Pause Full')).length,
      },
    }),
  );

  if (process.env.MANGA_MEMORY_TEST_RECREATE === 'true') {
    for (const sampler of samplers.splice(0)) sampler.stop();

    await beginDownload('broken');
    await waitFor(async () => {
      const job = await downloadState('broken');

      if (job?.status === 'FAILED') throw new Error(JSON.stringify(job));

      return job?.status === 'COMPLETED_WITH_WARNING';
    }, 'corrupt image fallback');
    const broken = await chapter('broken');

    assert.equal(broken.images.length, 1);
    const brokenOutput = await fetch(base + `/api/reader/readings/${broken.readingId}/images/0`, {
      headers: { cookie },
      signal: AbortSignal.timeout(10_000),
    });

    assert.equal(brokenOutput.status, 200);
    assert.deepEqual(Buffer.from(await brokenOutput.arrayBuffer()), await readFile(path.join(temporary, 'broken.png')));

    await beginDownload('cancel');
    const processing = await waitFor(async () => {
      const job = await downloadState('cancel');

      if (isComplete(job)) throw new Error('Cancellation fixture finished too soon');

      return job?.status === 'PROCESSING' && job;
    }, 'cancellable conversion');
    const vipsProcesses = () => docker('exec', application, 'sh', '-c', 'grep -lx vips /proc/[0-9]*/comm 2>/dev/null || true');

    await waitFor(vipsProcesses, 'active libvips process');
    await api(`/downloads/${processing.id}/cancel`, 'POST');
    await waitFor(async () => (await downloadState('cancel'))?.status === 'CANCELLED', 'cancelled conversion');
    await waitFor(async () => !(await vipsProcesses()), 'libvips process shutdown');
    await waitFor(
      async () => !(await docker('exec', application, 'sh', '-c', 'find /downloads/staging/.processing -mindepth 1 -print -quit')),
      'processing cleanup',
    );
    console.log('Verified corrupt-image fallback and cancellation of an active libvips conversion.');

    await docker('stop', '--time', '1', `${project}-files`);
    await compose('up', '-d', '--no-build', '--no-deps', '--force-recreate', 'application');
    await startApplication();
    assert.equal((await api('/setup')).required, false);
    assert.ok((await compose('logs', 'application')).includes(`Picked up JAVA_TOOL_OPTIONS: ${runtimeOptions}`));
    await api('/auth/login', 'POST', { username: 'fixture-admin', password });
    const reopened = await chapter('convert');

    assert.equal(reopened.origin, 'downloaded');
    assert.deepEqual(reopened.images, converted.images);
    await readPage(reopened.readingId);
    console.log('Recreated the application and verified the existing database and download.');
  }
} catch (error) {
  console.error(error.message);
  const logs = await compose('logs', '--tail', '20', 'application').catch(() => '');

  if (logs) console.error(logs.slice(-3500));

  throw error;
} finally {
  for (const sampler of samplers) sampler.stop();

  await docker('stop', '--time', '1', `${project}-files`).catch(() => {});

  try {
    await compose('down', '--volumes', '--remove-orphans', '--timeout', '5');
  } finally {
    await rm(temporary, { recursive: true, force: true });
  }
}
