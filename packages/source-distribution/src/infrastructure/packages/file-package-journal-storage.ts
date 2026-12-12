import { randomUUID } from 'node:crypto';
import { mkdir, open, readFile, readdir, rename, rm } from 'node:fs/promises';
import { resolve } from 'node:path';
import { assertPackageJournalRecord, packageJournalKey } from '@manga-happiness/source-packages';
import type { PackageJournalRecord, PackageJournalStorage } from '@manga-happiness/source-packages';

/** Durable package operation journal for standalone tools, one atomic JSON file per operation step. */
export class FilePackageJournalStorage implements PackageJournalStorage {
  private directory: string;

  constructor(root: string) {
    this.directory = resolve(root, 'package-operations');
  }

  async load(): Promise<PackageJournalRecord[]> {
    await mkdir(this.directory, { recursive: true });
    const records: PackageJournalRecord[] = [];

    for (const file of await readdir(this.directory)) {
      const key = /^([a-f0-9]{64})\.json$/.exec(file)?.[1];

      if (!key) {
        continue;
      }

      const record = JSON.parse(await readFile(resolve(this.directory, file), 'utf8')) as PackageJournalRecord;

      assertPackageJournalRecord(record, key);
      records.push(record);
    }

    return records;
  }

  async save(record: PackageJournalRecord): Promise<void> {
    await mkdir(this.directory, { recursive: true });
    const destination = resolve(this.directory, packageJournalKey(record.command) + '.json');
    const temporary = resolve(this.directory, '.pending-' + randomUUID());
    const file = await open(temporary, 'wx');

    try {
      await file.writeFile(JSON.stringify(record) + '\n');
      await file.sync();
    } finally {
      await file.close();
    }

    try {
      await rename(temporary, destination);
    } finally {
      await rm(temporary, { force: true });
    }
  }
}
