import { readdir, readFile } from 'node:fs/promises';

/**
 * Kills processes of this runner's own user that were orphaned by a previous generation (a
 * browser or virtual display left behind by a crash). Only Linux exposes this through `/proc`;
 * elsewhere it does nothing. Never touches processes of other users, and does nothing unless
 * the runner runs under its own user, different from its launcher's.
 */
export async function cleanupOrphans(log: (line: string) => void): Promise<void> {
  if (process.platform !== 'linux' || typeof process.getuid !== 'function') {
    return;
  }

  const uid = process.getuid();
  const launcher = await readFile(`/proc/${process.ppid}/status`, 'utf8').catch(() => '');

  // Only under the dedicated runner user (started by the launcher of another user): in
  // development the runner shares the developer's user and must not touch their processes.
  if (Number(/^Uid:\s+(\d+)/m.exec(launcher)?.[1] ?? uid) === uid) {
    return;
  }

  let killed = 0;

  for (const entry of await readdir('/proc').catch(() => [] as string[])) {
    const pid = Number(entry);

    if (!Number.isSafeInteger(pid) || pid === process.pid || pid === process.ppid) {
      continue;
    }

    const status = await readFile(`/proc/${pid}/status`, 'utf8').catch(() => '');
    const owner = /^Uid:\s+(\d+)/m.exec(status)?.[1];
    const parent = /^PPid:\s+(\d+)/m.exec(status)?.[1];

    if (Number(owner) === uid && Number(parent) === 1) {
      try {
        process.kill(pid, 'SIGKILL');
        killed++;
      } catch {
        // Already gone.
      }
    }
  }

  if (killed > 0) {
    log(`Runner start cleaned ${killed} orphaned process(es) of its own user`);
  }
}
