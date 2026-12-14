import { spawn, spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { existsSync } from 'node:fs';
import { createRequire } from 'node:module';
import path from 'node:path';

const project = new URL('../', import.meta.url);
const releaseTag = /^v\d+\.\d+\.\d+(?:-[\w.-]+)?(?:\+[\w.-]+)?$/;
const commitHash = /^[a-f\d]{7,64}$/i;

function git(...args) {
  const result = spawnSync('git', args, { cwd: project, encoding: 'utf8', windowsHide: true });

  return result.status === 0 ? result.stdout.trim() : '';
}

function buildVersion() {
  // Docker builds have no .git; use the release ref or revision supplied by the build job.
  const supplied = process.env.MANGA_BUILD_VERSION?.trim() ?? '';

  if (releaseTag.test(supplied)) return supplied;
  if (commitHash.test(supplied)) return supplied.slice(0, 7);
  if (!existsSync(new URL('.git', project))) return 'dev';
  const tag = git('tag', '--points-at', 'HEAD', '--sort=-version:refname')
    .split(/\r?\n/)
    .find((name) => releaseTag.test(name));
  const commit = tag ? '' : git('rev-parse', '--verify', 'HEAD');

  return tag ?? (commitHash.test(commit) ? commit.slice(0, 7) : 'dev');
}

// Runs the Angular CLI of the frontend workspace (`ng build`, `ng serve`) with a fresh frontend
// build identifier, defined as the global `MANGA_FRONTEND_BUILD`. Every production build and every
// development server start gets its own value, so browser tabs of different builds never share the
// event channels of `SseCoordinator`. The value is random: it names a build, never its contents.
const build = `${Date.now().toString(36)}-${randomBytes(6).toString('hex')}`;
const cli = createRequire(path.join(process.cwd(), 'package.json')).resolve('@angular/cli/bin/ng.js');
const child = spawn(
  process.execPath,
  [
    cli,
    ...process.argv.slice(2),
    '--define',
    `MANGA_FRONTEND_BUILD=${JSON.stringify(build)}`,
    '--define',
    `MANGA_BUILD_VERSION=${JSON.stringify(buildVersion())}`,
  ],
  { stdio: 'inherit' },
);

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => child.kill(signal));
}

child.on('exit', (code, signal) => {
  process.exitCode = code ?? (signal ? 1 : 0);
});
