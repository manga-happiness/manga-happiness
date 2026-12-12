import { parseSourceManifest, parseSourcePackageMetadata, SourceError, compareSourceVersions } from '@manga-happiness/extractor-sdk';
import { digest } from '../../domain/services/package-journal-records.js';
import type { PackageCommand } from '../../domain/models/package/package-command.js';
import type { PackageJournalRecord } from '../../domain/models/package/package-journal-record.js';
import type { PackageOperationResult } from '../../domain/models/package/package-operation-result.js';
import type { PackageOperationSnapshot } from '../../domain/models/package/package-operation-snapshot.js';
import type { PackageOperationState } from '../../domain/models/package/package-operation-state.js';
import type { PackageLifecycleHost } from '../ports/package-lifecycle-host.js';
import type { PackageJournalStorage } from '../stores/package-journal-storage.js';
import { isTerminalPackageOperation, packageOperationKey } from '../../domain/services/package-operations.js';

/** Persisted intent, idempotent effects and explicit reconciliation; never stores source credentials. */
export class PackageOperationJournal {
  private records = new Map<string, PackageJournalRecord>();
  private executions = new Map<string, { controller: AbortController; done: Promise<void> }>();
  private sources = new Set<string>();
  private closed = false;
  private admission: Promise<unknown> = Promise.resolve();

  constructor(
    private readonly host: PackageLifecycleHost,
    private readonly storage: PackageJournalStorage,
    private readonly now: () => number = Date.now,
  ) {}

  async initialize(): Promise<void> {
    await this.host.catalog.initialize();

    for (const record of await this.storage.load()) {
      if (this.records.has(packageOperationKey(record.command))) {
        throw new SourceError('INVALID_SOURCE_PACKAGE', 'Duplicate journal operation');
      }

      this.records.set(packageOperationKey(record.command), record);
    }

    for (const record of [...this.records.values()].sort((a, b) => a.snapshot.updatedAt - b.snapshot.updatedAt)) {
      if (isTerminalPackageOperation(record.snapshot.state)) {
        continue;
      }

      this.records.set(packageOperationKey(record.command), {
        ...record,
        snapshot: { ...record.snapshot, state: 'RECONCILING' },
      });
      await this.run(this.records.get(packageOperationKey(record.command))!);
    }
  }

  snapshots(operationId?: string): PackageOperationSnapshot[] {
    return structuredClone(
      [...this.records.values()]
        .filter((record) => operationId === undefined || record.command.operationId === operationId)
        .map((record) => record.snapshot),
    );
  }

  reconciling(sourceId: string): boolean {
    return [...this.records.values()].some((record) => record.command.sourceId === sourceId && record.snapshot.state === 'RECONCILING');
  }

  submit(input: PackageCommand): Promise<PackageOperationSnapshot> {
    const action = this.admission.then(() => this.admit(input));

    this.admission = action.catch(() => {});

    return action;
  }

  private async admit(input: PackageCommand): Promise<PackageOperationSnapshot> {
    if (this.closed) {
      throw new SourceError('CANCELLED', 'Package journal is closed');
    }

    const command = structuredClone(input);

    if (
      !['PREPARE', 'ACTIVATE', 'REMOVE', 'DISCARD'].includes(command.step) ||
      (command.expectedRevision !== null && !/^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$/.test(command.expectedRevision))
    ) {
      throw new SourceError('INVALID_ARGUMENT', 'Invalid package step or expected revision');
    }

    if (!/^[A-Za-z0-9_.:-]{1,128}$/.test(command.operationId) || !/^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$/.test(command.sourceId)) {
      throw new SourceError('INVALID_ARGUMENT', 'Invalid package operation identity');
    }

    if (command.step === 'PREPARE') {
      const manifest = parseSourceManifest(command.offer.manifest);

      if (!('artifactId' in command)) {
        throw new SourceError('INVALID_ARGUMENT', 'Package preparation requires a received artifact');
      }

      command.offer = { manifest, package: parseSourcePackageMetadata(command.offer.package) };

      if (command.offer.manifest.id !== command.sourceId) {
        throw new SourceError('IDENTITY_CONFLICT', 'Package offer belongs to another source');
      }
    }

    const fingerprint = digest(command);
    const key = packageOperationKey(command);
    const prior = this.records.get(key);

    if (prior) {
      if (prior.fingerprint !== fingerprint) {
        throw new SourceError('SOURCE_OPERATION_CONFLICT', 'Operation step already has different arguments');
      }

      if (prior.snapshot.state === 'FAILED' && (command.step === 'REMOVE' || command.step === 'DISCARD')) {
        const retry = {
          ...prior,
          snapshot: {
            ...prior.snapshot,
            state: 'RECONCILING' as const,
            revision: prior.snapshot.revision + 1,
            updatedAt: this.now(),
          },
        };

        await this.storage.save(retry);
        this.records.set(key, retry);
        this.start(retry);

        return structuredClone(retry.snapshot);
      }

      if (!isTerminalPackageOperation(prior.snapshot.state) && !this.executions.has(key)) {
        this.start(prior);
      }

      return structuredClone(prior.snapshot);
    }

    if (
      this.sources.has(command.sourceId) ||
      [...this.records.values()].some(
        (record) => record.command.sourceId === command.sourceId && !isTerminalPackageOperation(record.snapshot.state),
      )
    ) {
      throw new SourceError('SOURCE_OPERATION_CONFLICT', 'Another package operation owns this source');
    }

    const current = this.host.catalog.get(command.sourceId);

    if (
      command.step === 'PREPARE' &&
      current &&
      command.reinstall !== true &&
      compareSourceVersions(command.offer.manifest.version, current.manifest.version) <= 0
    ) {
      throw new SourceError('SOURCE_VERSION_NOT_NEWER', 'Updates require a newer source code version');
    }

    if (
      (current?.revision ?? null) !== command.expectedRevision &&
      !(command.step === 'REMOVE' && !current && command.expectedRevision !== null)
    ) {
      throw new SourceError('STALE_SOURCE_REVISION', 'Installed source compare-and-set failed');
    }

    if (command.step === 'ACTIVATE') {
      if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$/.test(command.targetRevision) || command.targetRevision === command.expectedRevision) {
        throw new SourceError('INVALID_ARGUMENT', 'A new safe source revision is required');
      }

      if (
        [...this.records.values()].some(
          (record) =>
            record.command.step === 'ACTIVATE' &&
            record.command.sourceId === command.sourceId &&
            record.command.targetRevision === command.targetRevision,
        )
      ) {
        throw new SourceError('STALE_SOURCE_REVISION', 'Source revision has already been used');
      }

      this.prepared(command);
    }

    if (command.step === 'DISCARD') {
      this.prepared(command);
    }

    const record: PackageJournalRecord = {
      formatVersion: 1,
      command,
      fingerprint,
      ...(current ? { previousHash: current.hash } : {}),
      snapshot: {
        operationId: command.operationId,
        sourceId: command.sourceId,
        step: command.step,
        state: 'RUNNING',
        revision: 1,
        updatedAt: this.now(),
      },
    };

    try {
      await this.storage.save(record);
    } catch {
      this.records.set(key, {
        ...record,
        snapshot: { ...record.snapshot, state: 'RECONCILING', errorCode: 'JOURNAL_WRITE_FAILED' },
      });

      throw new SourceError('SOURCE_OPERATION_CONFLICT', 'Package intent durability needs reconciliation');
    }

    this.records.set(key, record);
    this.start(record);

    return structuredClone(record.snapshot);
  }

  private prepared(command: PackageCommand & { hash: string }): PackageOperationResult {
    if (!/^[a-f0-9]{64}$/.test(command.hash)) {
      throw new SourceError('INVALID_ARGUMENT', 'Invalid prepared package hash');
    }

    const prior = this.records.get(packageOperationKey({ operationId: command.operationId, step: 'PREPARE' }));

    if (
      prior?.snapshot.state !== 'SUCCEEDED' ||
      prior.command.sourceId !== command.sourceId ||
      (command.step === 'ACTIVATE' &&
        'artifactId' in prior.command &&
        prior.command.targetRevision !== undefined &&
        command.targetRevision !== prior.command.targetRevision) ||
      prior.snapshot.result?.hash !== command.hash ||
      !prior.snapshot.result.manifest
    ) {
      throw new SourceError('SOURCE_PACKAGE_OPERATION_NOT_FOUND', 'A matching prepared operation is required');
    }

    return prior.snapshot.result;
  }

  private start(record: PackageJournalRecord): void {
    const key = packageOperationKey(record.command);

    if (this.executions.has(key)) {
      return;
    }

    const controller = new AbortController();

    this.sources.add(record.command.sourceId);
    const done = Promise.resolve()
      .then(() => this.run(record, controller.signal))
      .finally(() => {
        this.sources.delete(record.command.sourceId);
        this.executions.delete(key);
      });

    this.executions.set(key, { controller, done });
    void done.catch(() => {});
  }

  private async effect(record: PackageJournalRecord, signal?: AbortSignal): Promise<PackageOperationResult> {
    const command = record.command;
    const current = this.host.catalog.get(command.sourceId);

    if (
      command.step === 'ACTIVATE' &&
      current?.activationOperationId === command.operationId &&
      current.revision === command.targetRevision &&
      current.hash === command.hash
    ) {
      return { installation: current };
    }

    if (command.step === 'REMOVE') {
      const removed = this.host.catalog.removed(command.sourceId);

      if (!current && removed?.operationId === command.operationId && removed.revision === command.expectedRevision) {
        await this.host.cleanupRemoved?.(command.sourceId, removed.revision);

        // A shared package stays while another installation or pending preparation still uses it.
        if (!this.referenced(removed.hash, command.operationId)) {
          await this.host.catalog.packages.discard(removed.hash);
        }

        return { hash: removed.hash };
      }
    }

    if (
      (current?.revision ?? null) !== command.expectedRevision &&
      !(command.step === 'REMOVE' && !current && command.expectedRevision !== null)
    ) {
      throw new SourceError('STALE_SOURCE_REVISION', 'Package operation was fenced by a different installation');
    }

    signal?.throwIfAborted();

    switch (command.step) {
      case 'PREPARE': {
        const prepared = await this.host.prepareArtifact?.(command, signal);

        if (!prepared) {
          throw new SourceError('INVALID_SOURCE_PACKAGE', 'Received package is unavailable');
        }

        return {
          packageVersion: prepared.packageVersion,
          hash: prepared.hash,
          manifest: prepared.manifest,
        };
      }
      case 'ACTIVATE': {
        const result = this.prepared(command);
        const prepared = await this.host.catalog.packages.restore(command.hash, result.manifest!, result.packageVersion ?? 1);

        return {
          installation: await this.host.activate(prepared, command.targetRevision, command.expectedRevision, signal, command.operationId),
        };
      }
      case 'REMOVE':
        if (command.expectedRevision === null) {
          throw new SourceError('INVALID_ARGUMENT', 'Removal requires an installed revision');
        }

        await this.host.remove(command.sourceId, command.expectedRevision, signal, command.operationId);

        return record.previousHash ? { hash: record.previousHash } : {};
      case 'DISCARD': {
        this.prepared(command);

        if (!this.referenced(command.hash, command.operationId)) {
          await this.host.catalog.packages.discard(command.hash);
        }

        return { hash: command.hash };
      }
    }
  }

  /**
   * Whether an installation or another operation's pending preparation still uses the package hash. A
   * preparation stops being pending once it is discarded or activated; an activated one counts through the
   * installation catalogue instead.
   */
  private referenced(hash: string, operationId: string): boolean {
    const settled = (id: string) =>
      this.records.has(packageOperationKey({ operationId: id, step: 'DISCARD' })) ||
      this.records.get(packageOperationKey({ operationId: id, step: 'ACTIVATE' }))?.snapshot.state === 'SUCCEEDED';

    return (
      this.host.catalog.list().some((entry) => entry.hash === hash) ||
      [...this.records.values()].some(
        (entry) =>
          entry.command.operationId !== operationId &&
          entry.command.step === 'PREPARE' &&
          entry.snapshot.state === 'SUCCEEDED' &&
          entry.snapshot.result?.hash === hash &&
          !settled(entry.command.operationId),
      )
    );
  }

  private async run(record: PackageJournalRecord, signal?: AbortSignal): Promise<void> {
    try {
      await this.storage.save(record);
    } catch {
      this.records.set(packageOperationKey(record.command), {
        ...record,
        snapshot: { ...record.snapshot, state: 'RECONCILING', errorCode: 'JOURNAL_WRITE_FAILED' },
      });

      return;
    }

    let state: PackageOperationState = 'SUCCEEDED';
    let result: PackageOperationResult | undefined;
    let errorCode: string | undefined;

    try {
      result = await this.effect(record, signal);
    } catch (error) {
      const current = this.host.catalog.get(record.command.sourceId);
      const removed = this.host.catalog.removed(record.command.sourceId);

      if (
        record.command.step === 'ACTIVATE' &&
        current?.activationOperationId === record.command.operationId &&
        current.hash === record.command.hash &&
        current.revision === record.command.targetRevision
      ) {
        result = { installation: current };
      } else if (record.command.step === 'REMOVE' && removed?.operationId === record.command.operationId && !current) {
        state = 'RECONCILING';
        errorCode = 'CLEANUP_PENDING';
      } else {
        state = signal?.aborted ? 'CANCELLED' : 'FAILED';
        errorCode = error instanceof SourceError ? error.code : signal?.aborted ? 'CANCELLED' : 'PACKAGE_OPERATION_FAILED';
      }
    }

    const next: PackageJournalRecord = {
      ...record,
      snapshot: {
        operationId: record.command.operationId,
        sourceId: record.command.sourceId,
        step: record.command.step,
        state,
        revision: record.snapshot.revision + 1,
        updatedAt: this.now(),
        ...(result ? { result } : {}),
        ...(errorCode ? { errorCode } : {}),
      },
    };

    try {
      await this.storage.save(next);
      this.records.set(packageOperationKey(record.command), next);
    } catch {
      this.records.set(packageOperationKey(record.command), {
        ...record,
        snapshot: { ...record.snapshot, state: 'RECONCILING', errorCode: 'JOURNAL_WRITE_FAILED' },
      });
    }
  }

  cancel(operationId: string): PackageOperationSnapshot[] {
    for (const [key, execution] of this.executions) {
      if (this.records.get(key)?.command.operationId === operationId) {
        execution.controller.abort(new DOMException('Package operation cancelled', 'AbortError'));
      }
    }

    return this.snapshots(operationId);
  }

  async close(): Promise<void> {
    this.closed = true;
    await this.admission;

    for (const execution of this.executions.values()) {
      execution.controller.abort(new DOMException('Runtime stopped', 'AbortError'));
    }

    await Promise.allSettled([...this.executions.values()].map((execution) => execution.done));
  }
}
