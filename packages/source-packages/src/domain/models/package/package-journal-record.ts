import type { PackageCommand } from './package-command.js';
import type { PackageOperationSnapshot } from './package-operation-snapshot.js';

export interface PackageJournalRecord {
  formatVersion: 1;
  command: PackageCommand;
  fingerprint: string;
  previousHash?: string;
  snapshot: PackageOperationSnapshot;
}
