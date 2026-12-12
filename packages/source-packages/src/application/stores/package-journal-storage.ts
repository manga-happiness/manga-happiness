import type { PackageJournalRecord } from '../../domain/models/package/package-journal-record.js';

export interface PackageJournalStorage {
  load(): Promise<PackageJournalRecord[]>;
  save(record: PackageJournalRecord): Promise<void>;
}
