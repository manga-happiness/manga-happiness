import { spawn } from 'node:child_process';
import type { ChildProcess } from 'node:child_process';
import { chmod, mkdir, rm, stat } from 'node:fs/promises';
import { resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

/**
 * Xvfb plus x11vnc for one human intervention, started only while it lasts. The VNC server listens
 * on a unix socket that only the application group can open (the backend bridges it to noVNC);
 * it never opens a TCP port.
 */
export class VirtualDisplay {
  private constructor(
    readonly display: string,
    readonly socket: string,
    private readonly processes: ChildProcess[],
  ) {}

  /** Starts a display, or returns undefined where Xvfb/x11vnc cannot run (non-Linux development). */
  static async start(runtimeDirectory: string, name: string, log: (line: string) => void): Promise<VirtualDisplay | undefined> {
    if (process.platform !== 'linux' || !/^[A-Za-z0-9_.:-]{1,128}$/.test(name)) {
      return undefined;
    }

    const number = 100 + Math.floor(Math.random() * 800);
    const display = `:${number}`;
    const directory = resolve(runtimeDirectory, 'vnc');
    const socket = resolve(directory, `${name.replace(/[^A-Za-z0-9_-]/g, '_')}.sock`);

    // The backend (application group) must reach the socket. The directory takes that group and
    // the setgid bit from the runtime volume only when created with them kept: the runner is not
    // in the application group, so a later chmod would drop the setgid bit (and the socket would
    // get the runner's group). Its own umask would hide the directory from the group.
    const umask = process.umask(0o027);

    try {
      await mkdir(directory, { recursive: true });
    } finally {
      process.umask(umask);
    }

    await rm(socket, { force: true });
    const processes: ChildProcess[] = [];

    try {
      await started(spawn('Xvfb', [display, '-screen', '0', '1280x900x24', '-nolisten', 'tcp'], { stdio: 'ignore' }), processes);
      await delay(300);
      // `-rfbport 0` keeps x11vnc off TCP; it serves only the unix socket.
      await started(
        spawn('x11vnc', ['-display', display, '-unixsock', socket, '-rfbport', '0', '-forever', '-shared', '-nopw', '-quiet'], {
          stdio: 'ignore',
        }),
        processes,
      );

      for (let attempt = 0; attempt < 50; attempt++) {
        if (await stat(socket).catch(() => undefined)) {
          break;
        }

        await delay(100);
      }

      // Owner and group only: the backend runs in the application group; other users cannot connect.
      await chmod(socket, 0o660);

      return new VirtualDisplay(display, socket, processes);
    } catch (error) {
      log('Virtual display could not start for an intervention');

      for (const child of processes) {
        child.kill('SIGKILL');
      }

      void error;

      return undefined;
    }
  }

  async stop(): Promise<void> {
    for (const child of this.processes.reverse()) {
      child.kill('SIGTERM');
    }

    await rm(this.socket, { force: true });
  }
}

/**
 * Waits until [child] has started and keeps it in [processes]. A missing executable rejects here
 * instead of raising an unhandled `error` event that would end the solver process.
 */
async function started(child: ChildProcess, processes: ChildProcess[]): Promise<void> {
  processes.push(child);
  await new Promise<void>((resolve, reject) => {
    child.once('spawn', resolve);
    child.once('error', reject);
  });
  // Later errors (a failed kill, for example) must not end the solver either.
  child.on('error', () => {});
}
