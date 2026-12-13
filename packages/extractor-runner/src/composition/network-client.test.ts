import { spawn } from 'node:child_process';
import { mkdtemp } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { describe, expect, it } from 'vitest';
import { validate } from '@manga-happiness/runtime-protocol';
import type { ProcessLogRecord } from '../application/models/process-log-record.js';
import { loadNetworkClient } from './network-client.js';

const main = fileURLToPath(new URL('../../dist/composition/main.js', import.meta.url));

describe('runner network client', () => {
  it('logs why the client did not load, with the expected version and the platform', async () => {
    const records: ProcessLogRecord[] = [];
    const loaded = await loadNetworkClient({ write: (record) => records.push(record) }, async () => {
      throw new Error('wrapper', { cause: new Error("Cannot find module 'impit-linux-x64-gnu'\nRequire stack: ...") });
    });

    expect(loaded).toBe(false);
    expect(records).toHaveLength(1);
    expect(records[0]!.level).toBe('error');
    expect(records[0]!.message).toContain('impit 0.14.10');
    expect(records[0]!.message).toContain(`platform ${process.platform}, architecture ${process.arch}, libc `);
    expect(records[0]!.message).toContain("Error: Cannot find module 'impit-linux-x64-gnu'");
    expect(records[0]!.message).not.toContain('Require stack');
    expect(records[0]!.message).toContain('cannot reach any source');
  });

  it.each([[[]], [['search', '--packages-root', '.', '--hash', 'e'.repeat(64), '--manifest', '-']]])(
    'ends the runner %j before any frame when the client cannot load',
    async (args) => {
      const child = spawn(process.execPath, [main, ...args], {
        stdio: ['pipe', 'pipe', 'pipe'],
        env: {
          ...process.env,
          MANGA_IMPIT_ENTRY: pathToFileURL(join(tmpdir(), 'missing-impit', 'index.wrapper.js')).href,
          MANGA_RUNTIME_DIRECTORY: await mkdtemp(join(tmpdir(), 'runner-client-')),
        },
      });
      let stdout = '';
      let stderr = '';

      child.stdout.on('data', (data: Buffer) => (stdout += data.toString()));
      child.stderr.on('data', (data: Buffer) => (stderr += data.toString()));
      const code = await new Promise<number | null>((resolve) => child.once('exit', resolve));
      const lines = stderr
        .trim()
        .split('\n')
        .map((line) => JSON.parse(line) as { l: string; m: string });

      expect(code).toBe(70);
      expect(stdout).toBe('');
      lines.forEach((line) => expect(() => validate('ProcessLogLine', line)).not.toThrow());
      expect(lines.filter((line) => line.l === 'error')).toEqual([
        expect.objectContaining({
          m: expect.stringMatching(/impit 0\.14\.10, did not load \(platform \w+, architecture \w+, libc [^)]+\)/),
        }),
      ]);
    },
  );
});
