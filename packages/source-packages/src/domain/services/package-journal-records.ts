import { createHash } from 'node:crypto';
import { SourceError } from '@manga-happiness/extractor-sdk';
import { canonicalJson } from './canonical-json.js';
import type { PackageCommand } from '../models/package/package-command.js';
import type { PackageJournalRecord } from '../models/package/package-journal-record.js';
import { packageOperationKey } from './package-operations.js';

export const digest = (value: unknown) => createHash('sha256').update(canonicalJson(value)).digest('hex');

/** Stable storage key of a journal record: the digest of its operation ID and step. */
export function packageJournalKey(command: Pick<PackageCommand, 'operationId' | 'step'>): string {
  return digest(packageOperationKey(command));
}

/** Rejects a stored journal record whose key, fingerprint or states are not consistent. */
export function assertPackageJournalRecord(record: PackageJournalRecord, key: string): void {
  if (
    record.formatVersion !== 1 ||
    !record.command ||
    !record.snapshot ||
    packageJournalKey(record.command) !== key ||
    digest(record.command) !== record.fingerprint ||
    !['PREPARE', 'ACTIVATE', 'REMOVE', 'DISCARD'].includes(record.command.step) ||
    (record.command.step === 'PREPARE' && !('artifactId' in record.command)) ||
    !['RUNNING', 'RECONCILING', 'SUCCEEDED', 'FAILED', 'CANCELLED'].includes(record.snapshot.state) ||
    record.snapshot.operationId !== record.command.operationId ||
    record.snapshot.sourceId !== record.command.sourceId ||
    record.snapshot.step !== record.command.step ||
    !Number.isSafeInteger(record.snapshot.revision) ||
    record.snapshot.revision < 1
  ) {
    throw new SourceError('INVALID_SOURCE_PACKAGE', 'Invalid package operation journal');
  }
}
