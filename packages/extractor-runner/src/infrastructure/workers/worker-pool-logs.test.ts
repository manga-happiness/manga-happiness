import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import type { ProcessLogRecord } from '../../application/models/process-log-record.js';
import { fixtureRunner, manifest, search, TestServer } from '../../../test/stdio-fixtures.js';

let server: TestServer;

beforeEach(async () => {
  server = await new TestServer().start();
});
afterEach(async () => {
  await server.close();
});

describe('worker logs', () => {
  it('carries the operation context set by the runtime, never by the source', async () => {
    const records: ProcessLogRecord[] = [];
    const { runner, load, operation } = await fixtureRunner(server, { records: { write: (record) => records.push(record) } });

    try {
      await load();
      await runner.submit(search('logging', 'log', 'background'));
      await expect.poll(() => operation('logging')?.operation.state).toBe('SUCCEEDED');
      await expect.poll(() => records.find((record) => record.message === 'console warning')).toBeDefined();
      await expect.poll(() => records.find((record) => record.message.includes('forged'))).toBeDefined();

      const context = { source: manifest.id, op: 'logging', wait: 'background' };
      const tagged = records.find((record) => record.message === 'page without image')!;

      expect(tagged.level).toBe('warn');
      expect(tagged.ctx).toMatchObject(context);
      expect(tagged.ctx?.worker).toMatch(/^[0-9]+$/);
      expect(tagged.tags).toEqual({ cdn: 'b', source: 'other-source' });
      expect(records.find((record) => record.message === 'console warning')).toMatchObject({ level: 'warn', ctx: context });
      // A source record below info never leaves the runner.
      expect(records.some((record) => record.message === 'debug detail')).toBe(false);
      // JSON written on the worker's stdout is raw text with only the worker in its context.
      const forged = records.find((record) => record.message.includes('forged'))!;

      expect(forged.level).toBe('info');
      expect(Object.keys(forged.ctx ?? {})).toEqual(['worker']);
    } finally {
      await runner.close();
    }
  });

  it('keeps each concurrent operation in its own context', async () => {
    const records: ProcessLogRecord[] = [];
    const { runner, load, operation } = await fixtureRunner(server, { workers: 1, records: { write: (record) => records.push(record) } });

    try {
      await load();
      await runner.submit(search('first', 'slow-log-a', 'background'));
      await runner.submit(search('second', 'slow-log-b', 'interactive'));
      await expect.poll(() => server.waiting).toBe(2);
      server.releaseOne();
      server.releaseOne();
      await expect.poll(() => operation('first')?.operation.state).toBe('SUCCEEDED');
      await expect.poll(() => operation('second')?.operation.state).toBe('SUCCEEDED');
      await expect.poll(() => records.filter((record) => record.message.startsWith('after ')).length).toBe(2);

      expect(records.find((record) => record.message === 'after slow-log-a')?.ctx).toMatchObject({ op: 'first', wait: 'background' });
      expect(records.find((record) => record.message === 'after slow-log-b')?.ctx).toMatchObject({ op: 'second', wait: 'interactive' });
    } finally {
      await runner.close();
    }
  });
});
