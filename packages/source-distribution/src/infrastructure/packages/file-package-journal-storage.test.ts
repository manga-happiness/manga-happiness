import { createHash } from 'node:crypto';
import { mkdtemp, readdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, expect, test } from 'vitest';
import { packageJournalKey } from '@manga-happiness/source-packages';
import type { PackageJournalRecord } from '@manga-happiness/source-packages';
import { FilePackageJournalStorage } from './file-package-journal-storage.js';

const roots: string[] = [];

afterEach(async () => {
  await Promise.all(roots.splice(0).map((root) => rm(root, { recursive: true, force: true })));
});

async function storage() {
  const root = await mkdtemp(join(tmpdir(), 'package-journal-'));

  roots.push(root);

  return { root, storage: new FilePackageJournalStorage(root) };
}

function record(): PackageJournalRecord {
  const command = {
    expectedRevision: 'r1',
    operationId: 'operation-1',
    sourceId: 'test.source',
    step: 'REMOVE' as const,
  };

  return {
    formatVersion: 1,
    command,
    fingerprint: createHash('sha256').update(JSON.stringify(command)).digest('hex'),
    snapshot: {
      operationId: command.operationId,
      sourceId: command.sourceId,
      step: command.step,
      state: 'SUCCEEDED',
      revision: 1,
      updatedAt: 1,
    },
  };
}

test('saved records load back under their operation key', async () => {
  const { root, storage: journal } = await storage();
  const saved = record();

  await journal.save(saved);
  expect(await readdir(join(root, 'package-operations'))).toEqual([packageJournalKey(saved.command) + '.json']);
  expect(await journal.load()).toEqual([saved]);
});

test('a record with a changed command or stored under another key is rejected', async () => {
  const { root, storage: journal } = await storage();

  await journal.load();
  const tampered = record();

  tampered.command = { ...tampered.command, expectedRevision: 'r2' };
  await writeFile(join(root, 'package-operations', packageJournalKey(tampered.command) + '.json'), JSON.stringify(tampered));
  await expect(journal.load()).rejects.toMatchObject({ code: 'INVALID_SOURCE_PACKAGE' });

  const other = await storage();
  const misplaced = record();

  await other.storage.load();
  await writeFile(join(other.root, 'package-operations', 'a'.repeat(64) + '.json'), JSON.stringify(misplaced));
  await expect(other.storage.load()).rejects.toMatchObject({ code: 'INVALID_SOURCE_PACKAGE' });
});
