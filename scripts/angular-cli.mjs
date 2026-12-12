import { spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { createRequire } from 'node:module';
import path from 'node:path';

// Runs the Angular CLI of the frontend workspace (`ng build`, `ng serve`) with a fresh frontend
// build identifier, defined as the global `MANGA_FRONTEND_BUILD`. Every production build and every
// development server start gets its own value, so browser tabs of different builds never share the
// event channels of `SseCoordinator`. The value is random: it names a build, never its contents.
const build = `${Date.now().toString(36)}-${randomBytes(6).toString('hex')}`;
const cli = createRequire(path.join(process.cwd(), 'package.json')).resolve('@angular/cli/bin/ng.js');
const child = spawn(process.execPath, [cli, ...process.argv.slice(2), '--define', `MANGA_FRONTEND_BUILD=${JSON.stringify(build)}`], {
  stdio: 'inherit',
});

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => child.kill(signal));
}

child.on('exit', (code, signal) => {
  process.exitCode = code ?? (signal ? 1 : 0);
});
