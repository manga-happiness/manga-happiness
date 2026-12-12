// The controlled `test.kotlin` source for UI tests: its package is written into the backend's package
// store under the installation hash the UI migrations insert, and the backend runs it with the real
// runner (`packages/extractor-runner/dist`) over stdio. The source reads `control` and writes `stats`.
import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

const HASH = 'a'.repeat(64);

export const controlledManifest = {
  manifestVersion: 1,
  entrypoint: 'index.mjs',
  id: 'test.kotlin',
  name: 'Kotlin consumer fixture',
  language: 'pt-BR',
  version: '1.0.0',
  capabilities: {
    popular: false,
    latestUpdates: false,
    filters: true,
    dynamicFilters: false,
    preferences: true,
    browserVerification: false,
    imageUrlResolution: false,
    upstreamIdentity: 'offline',
  },
};

/** Writes the package of `test.kotlin` into `<dataDirectory>/source-packages/<hash>`. */
export async function storeControlledSource(project, dataDirectory, { control = null, stats = null } = {}) {
  const fixture = {
    manifest: controlledManifest,
    control,
    stats,
    image: path.join(project, 'packages/extractor-runner/test/fixtures/tall.png'),
  };
  const files = {
    'index.mjs': await readFile(path.join(project, 'packages/extractor-runner/test/kotlin-source.mjs'), 'utf8'),
    'fixture.json': JSON.stringify(fixture),
    'sources.json': JSON.stringify({ sources: [controlledManifest] }),
  };
  const root = path.join(dataDirectory, 'source-packages', HASH);

  await mkdir(path.join(root, 'files'), { recursive: true });

  for (const [name, text] of Object.entries(files)) {
    await writeFile(path.join(root, 'files', name), text);
  }

  await writeFile(
    path.join(root, 'inventory.json'),
    JSON.stringify({
      manifest: controlledManifest,
      sources: [controlledManifest],
      archiveBytes: 1,
      packageVersion: 1,
      files: Object.entries(files).map(([name, text]) => ({
        path: name,
        bytes: Buffer.byteLength(text),
        sha256: createHash('sha256').update(text).digest('hex'),
      })),
    }),
  );
}

/** Backend arguments that launch the built runner as a child process with its runtime under [directory]. */
export function runnerArguments(project, directory) {
  const command = [process.execPath, path.join(project, 'packages/extractor-runner/dist/composition/main.js')];

  return [`--manga.runner-command=${JSON.stringify(command)}`, `--manga.runtime-directory=${path.join(directory, 'runtime')}`];
}

/** Launches the application jar with the built stdio runner and owned test directories. */
export function launchBackend(project, directory, port, args = [], basePath = '') {
  const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin', process.platform === 'win32' ? 'java.exe' : 'java') : 'java';
  const child = spawn(
    java,
    [
      '--enable-native-access=ALL-UNNAMED',
      '-jar',
      'backend/server/build/executable/server.jar',
      `--manga.port=${port}`,
      '--manga.bind=127.0.0.1',
      ...runnerArguments(project, directory),
      '--manga.secrets-key=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=',
      `--manga.data-directory=${path.join(directory, 'business')}`,
      `--manga.download-directory=${path.join(directory, 'downloads')}`,
      `--manga.static-directory=${path.join(project, 'frontend/dist/browser')}`,
      ...args,
    ],
    {
      cwd: project,
      windowsHide: true,
      stdio: ['ignore', 'pipe', 'pipe'],
      ...(basePath ? { env: { ...process.env, MANGA_BASE_PATH: basePath } } : {}),
    },
  );
  let logs = '';
  let spawnError;

  for (const stream of [child.stdout, child.stderr]) {
    stream.on('data', (data) => {
      logs = (logs + data).slice(-64_000);
    });
  }

  child.on('error', (error) => {
    spawnError = error;
  });

  return {
    child,
    get logs() {
      return logs;
    },
    async waitUntilReady() {
      const deadline = Date.now() + 60_000;

      while (!spawnError && child.exitCode === null && child.signalCode === null && Date.now() < deadline) {
        const ready = await fetch(`http://127.0.0.1:${port}${basePath}/api/health`, { signal: AbortSignal.timeout(1000) }).then(
          (response) => response.ok,
          () => false,
        );

        if (ready) {
          return;
        }

        await delay(100);
      }

      throw new Error(`Application startup failed:\n${logs}`, { cause: spawnError });
    },
  };
}
