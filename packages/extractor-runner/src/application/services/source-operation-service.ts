import { createHash } from 'node:crypto';
import type { OperationWait } from '@manga-happiness/source-runtime';
import { CONTRACT_LEVELS, LEVEL_1_2, levelAtLeast, parseCommand, parseOperation } from '@manga-happiness/runtime-protocol';
import type { InterventionSnapshot, JsonValue, OperationSnapshot } from '@manga-happiness/runtime-protocol';
import { UnsupportedCapabilityError } from '@manga-happiness/extractor-sdk';
import type { MangaUpdate } from '@manga-happiness/extractor-sdk';
import { ReferenceTurns } from './reference-turns.js';
import type { SourceOperationOptions } from './source-operation-options.js';
import type { OperationRecord } from '../models/operation-record.js';
import type { ExecutionImage } from '../models/execution-image.js';
import type { ImageChunkSource } from '../models/image-chunk-source.js';
import type { UpstreamIdentityInput } from '../models/upstream-identity-input.js';
import { canonicalCommand, isOfflineIdentity, isTerminalOperationState } from '../../domain/services/operations.js';
import { RunnerError } from '../../domain/models/runtime/runner-error.js';
import { publicError } from '../../domain/services/public-error.js';
import { namedReferences } from '../../domain/services/references.js';
import { errorOrigin } from '../../domain/services/wire-errors.js';
import { withPublicChapterUrls } from '../../domain/services/chapter-urls.js';

const IMAGE_METHODS = new Set(['getImage', 'getCover', 'getChapterThumbnail']);
/** Methods whose page may name references that a source changes while it resolves the page. */
const PAGE_METHODS = new Set(['getImage', 'getImageUrl']);

/**
 * Admission, deadlines and bounded retention of source operations in one generation. Source code
 * runs in the worker pool; images go out as chunks right after the source returns them.
 */
export class SourceOperationService {
  private records = new Map<string, OperationRecord>();
  private turns = new ReferenceTurns();

  constructor(private readonly options: SourceOperationOptions) {}

  /** Wait class and deadline of a running operation, used by the solver queue. */
  waitOf(operationId: string): OperationWait | undefined {
    const record = this.records.get(operationId);

    if (!record) {
      return undefined;
    }

    return record.command.wait === 'interactive' ? { wait: 'interactive', deadline: record.snapshot.expiresAt } : { wait: 'background' };
  }

  /** Cancels the operations bound to a source revision that is being revoked. */
  revoke(sourceId: string, revision: string): void {
    for (const [id, record] of this.records) {
      if (record.command.sourceId === sourceId && record.binding.revision === revision) {
        this.abort(id, 'CANCELLED');
      }
    }
  }

  /** Follows an intervention on the operations that wait for it. */
  applyIntervention(snapshot: InterventionSnapshot): void {
    for (const id of snapshot.operationIds) {
      const operation = this.records.get(id);

      if (!operation || isTerminalOperationState(operation.snapshot.state)) {
        continue;
      }

      const waiting = ['WAITING_FOR_BROWSER', 'WAITING_FOR_HUMAN'].includes(snapshot.state);

      this.change(operation, {
        interventionId: snapshot.id,
        ...(waiting
          ? { state: 'WAITING_FOR_HUMAN' }
          : snapshot.state === 'RESOLVED' || snapshot.state === 'AUTO_SOLVING'
            ? { state: 'RUNNING' }
            : {}),
      });
    }
  }

  /** Number of operations that have not settled yet. */
  get active(): number {
    return [...this.records.values()].filter((record) => !isTerminalOperationState(record.snapshot.state)).length;
  }

  prune(): void {
    const now = this.options.now();

    for (const [id, record] of this.records) {
      if (isTerminalOperationState(record.snapshot.state) && record.retainedUntil <= now) {
        this.records.delete(id);
      }
    }
  }

  /**
   * Admits an operation. Resubmitting a known ID in this generation answers its known state
   * without running it again.
   */
  async submit(value: unknown): Promise<OperationSnapshot> {
    const command = parseCommand(value);

    this.prune();
    const fingerprint = createHash('sha256').update(canonicalCommand(command)).digest('hex');
    const prior = this.records.get(command.operationId);

    if (prior) {
      if (prior.fingerprint !== fingerprint) {
        throw new RunnerError('OPERATION_CONFLICT', 409, 'Operation ID already has different arguments');
      }

      this.options.events.publish({ t: 'operation', operation: structuredClone(prior.snapshot) });

      return structuredClone(prior.snapshot);
    }

    if (this.records.size >= this.options.maximum) {
      throw new RunnerError('CAPACITY_EXCEEDED', 503, 'Runtime operation retention is full');
    }

    const binding = await this.options.bindings.open(command.sourceId, command.sourceRevision);

    // Concurrent submitters can await the same context before either creates a record.
    if (this.records.has(command.operationId)) {
      return this.submit(command);
    }

    const session = binding.context.session;
    const offline = isOfflineIdentity(command);

    if (
      (command.sessionId && command.sessionId !== session.id) ||
      (command.generation !== undefined && command.generation !== session.generation)
    ) {
      throw new RunnerError('STALE_SESSION', 409, 'Expected source session generation does not match');
    }

    const now = this.options.now();
    const timeout = command.timeoutMs ?? this.options.defaultTimeoutMs ?? 120000;
    const record: OperationRecord = {
      command,
      fingerprint,
      binding,
      releaseRevision: binding.leases.acquire(),
      controller: new AbortController(),
      identity: session.configuredGeneration,
      snapshot: {
        operationId: command.operationId,
        sourceId: command.sourceId,
        sourceRevision: binding.revision,
        method: command.method,
        ...(offline ? {} : { sessionId: session.id, generation: session.generation }),
        revision: 1,
        state: 'RUNNING',
        startedAt: now,
        updatedAt: now,
        expiresAt: now + timeout,
      },
      retainedUntil: now + timeout + this.options.retention,
      timer: setTimeout(() => this.expire(command.operationId), timeout),
    };

    record.timer.unref();
    this.records.set(command.operationId, record);
    this.options.events.publish({ t: 'operation', operation: structuredClone(record.snapshot) });
    void this.execute(record);

    return structuredClone(record.snapshot);
  }

  cancel(id: string): void {
    this.abort(id, 'CANCELLED');
  }

  invalidateNetwork(sourceId: string): void {
    for (const record of this.records.values()) {
      if (record.command.sourceId === sourceId) {
        this.abort(record.command.operationId, 'FAILED', 'SESSION_INVALIDATED');
      }
    }
  }

  /** Stops every running operation; retained records stay until `clear`. */
  abortAll(): void {
    for (const id of this.records.keys()) {
      this.abort(id, 'CANCELLED');
    }
  }

  clear(): void {
    this.records.clear();
  }

  private change(record: OperationRecord, patch: Partial<OperationSnapshot>): void {
    record.snapshot = parseOperation({
      ...record.snapshot,
      ...patch,
      revision: record.snapshot.revision + 1,
      updatedAt: this.options.now(),
    });
    this.options.events.publish({ t: 'operation', operation: structuredClone(record.snapshot) });
  }

  private finish(record: OperationRecord, patch: Partial<OperationSnapshot>): void {
    clearTimeout(record.timer);
    record.retainedUntil = this.options.now() + this.options.retention;
    this.change(record, patch);
  }

  private async execute(record: OperationRecord): Promise<void> {
    const { command, binding } = record;
    let streaming = false;

    try {
      const { signal } = record.controller;
      const references = PAGE_METHODS.has(command.method)
        ? namedReferences(command.input, (text) => binding.references.has(text)).map((id) => `${binding.key} ${id}`)
        : [];
      // Only the source takes turns: an image goes out after its turn, together with the others.
      const result = await this.turns.run(references, signal, async () => {
        const answer = await this.options.executor.execute(
          {
            operationId: command.operationId,
            method: command.method,
            input: command.input,
            binding: binding.worker,
            interactive: command.wait === 'interactive',
            offline: isOfflineIdentity(command),
            references: binding.references.entries(),
            deadline: record.snapshot.expiresAt,
          },
          signal,
        );

        binding.references.apply(answer.references);

        return answer;
      });
      const identityChanged = record.snapshot.generation !== undefined && binding.context.session.configuredGeneration !== record.identity;

      if (record.controller.signal.aborted || identityChanged) {
        if (result.image) {
          await this.discard(result.image);
        }

        if (!record.controller.signal.aborted) {
          throw new RunnerError('STALE_SESSION', 409, 'Identity changed during operation');
        }

        return;
      }

      if (IMAGE_METHODS.has(command.method)) {
        const image = result.image;

        if (!image || !image.contentType.startsWith('image/')) {
          throw new RunnerError('INVALID_IMAGE', 502, 'Source returned an invalid image stream');
        }

        streaming = true;
        await this.stream(record, image);

        return;
      }

      this.finish(record, { state: 'SUCCEEDED', result: this.publicResult(record, result.value ?? null) });
    } catch (error) {
      if (!record.controller.signal.aborted && !isTerminalOperationState(record.snapshot.state)) {
        const failure = publicError(error);

        if (failure.code === 'INTERNAL_ERROR') {
          this.options.onUnexpected?.(record.command.method, errorOrigin(error));
        }

        this.finish(record, streaming ? this.interrupted() : { state: 'FAILED', error: failure });
      }
    } finally {
      record.releaseRevision();
      this.options.onSettled();
    }
  }

  private async stream(record: OperationRecord, image: ExecutionImage): Promise<void> {
    this.change(record, {
      state: 'STREAMING',
      stream: {
        contentType: image.contentType,
        ...(image.contentLength !== undefined ? { contentLength: image.contentLength } : {}),
      },
    });
    const next = this.chunks(image);

    try {
      await this.options.images.stream(
        record.command.operationId,
        record.command.wait === 'interactive',
        next.read,
        record.controller.signal,
      );
      this.finish(record, { state: 'STREAMED' });
    } catch (error) {
      await next.cancel();

      throw error;
    }
  }

  /** Reads an image either straight from the main-thread response or from its worker. */
  private chunks(image: ExecutionImage): { read: ImageChunkSource; cancel: () => Promise<void> } {
    const body = image.body;

    if ('relay' in body) {
      const prefix = body.prefix.map((buffer) => new Uint8Array(buffer));
      const reader = body.ended ? undefined : this.options.claimBody(body.relay);

      if (!body.ended && !reader) {
        throw new RunnerError('STREAM_INTERRUPTED', 502, 'Image response is no longer available');
      }

      return {
        read: async () => {
          const first = prefix.shift();

          if (first) {
            return first;
          }

          const chunk = await reader?.read();

          return chunk && !chunk.done ? chunk.value : undefined;
        },
        cancel: async () => {
          await reader?.cancel().catch(() => {});
        },
      };
    }

    const owner = body.owner ?? 0;

    return {
      read: () => this.options.executor.readStream(owner, body.stream),
      cancel: () => this.options.executor.cancelStream(owner, body.stream),
    };
  }

  private async discard(image: ExecutionImage): Promise<void> {
    await this.chunks(image)
      .cancel()
      .catch(() => {});
  }

  private interrupted(): Partial<OperationSnapshot> {
    return {
      state: 'STREAM_FAILED',
      error: { code: 'STREAM_INTERRUPTED', message: 'Image transfer did not finish', retryable: true },
    };
  }

  /** Normalizes what the backend may see of a JSON result. */
  private publicResult(record: OperationRecord, value: JsonValue): JsonValue {
    const { command } = record;

    if (command.method === 'getMangaUpdate') {
      // A level before 1.2 has no chapter thumbnails, so they never reach it.
      const thumbnails = levelAtLeast(this.options.level ?? CONTRACT_LEVELS[CONTRACT_LEVELS.length - 1]!, LEVEL_1_2);

      return withPublicChapterUrls(value as unknown as MangaUpdate, thumbnails) as unknown as JsonValue;
    }

    if (command.method === 'upstream-identity') {
      const input = command.input as unknown as UpstreamIdentityInput;

      if (record.binding.worker.manifest.capabilities.upstreamIdentity !== input.mode) {
        throw new UnsupportedCapabilityError('upstreamIdentity');
      }

      const works = value as { key: string }[];
      const keys = new Set(input.works.map((work) => work.key));

      if (!Array.isArray(works) || works.length > keys.size || works.some((work) => !keys.has(work.key))) {
        throw new RunnerError('INVALID_SOURCE_RESULT', 502, 'Source answered identities that were not requested');
      }

      return { direction: input.direction, works } as unknown as JsonValue;
    }

    return value;
  }

  /**
   * Deadline of an operation. Background work keeps waiting while it is queued for or taking part
   * in an automatic challenge resolution; an interactive wait there ends as a retryable solver
   * timeout instead of a generic one.
   */
  private expire(id: string): void {
    const record = this.records.get(id);

    if (!record || isTerminalOperationState(record.snapshot.state)) {
      return;
    }

    const solving = record.binding.context.controls.waitingForSolver?.(id) ?? false;
    // A person has the intervention's own deadline: ending the operation now would cancel the
    // intervention under them, often seconds after it opened, since the automatic phase spent the rest.
    const human = record.binding.context.controls.waitingForHuman?.(id) ?? false;

    if ((solving && record.command.wait === 'background') || human) {
      const timeout = record.command.timeoutMs ?? this.options.defaultTimeoutMs ?? 120000;

      clearTimeout(record.timer);
      record.timer = setTimeout(() => this.expire(id), timeout);
      record.timer.unref();
      const expiresAt = this.options.now() + timeout;

      record.retainedUntil = expiresAt + this.options.retention;
      this.change(record, { expiresAt });

      return;
    }

    this.abort(id, 'EXPIRED', solving ? 'CHALLENGE_SOLVER_TIMEOUT' : 'TIMEOUT');
  }

  private abort(
    id: string,
    state: 'CANCELLED' | 'EXPIRED' | 'FAILED',
    code: 'CANCELLED' | 'TIMEOUT' | 'CHALLENGE_SOLVER_TIMEOUT' | 'SESSION_INVALIDATED' = state === 'EXPIRED' ? 'TIMEOUT' : 'CANCELLED',
  ): void {
    const record = this.records.get(id);

    if (!record || isTerminalOperationState(record.snapshot.state)) {
      return;
    }

    record.controller.abort(new RunnerError(code, state === 'EXPIRED' ? 408 : 409, 'Operation stopped'));
    record.binding.context.controls.cancelOperation(id);
    this.finish(record, {
      state,
      error: {
        code,
        message: code === 'CHALLENGE_SOLVER_TIMEOUT' ? 'Timed out waiting for automatic challenge resolution' : 'Operation stopped',
        retryable: code === 'CHALLENGE_SOLVER_TIMEOUT' || code === 'SESSION_INVALIDATED',
      },
    });
  }
}
