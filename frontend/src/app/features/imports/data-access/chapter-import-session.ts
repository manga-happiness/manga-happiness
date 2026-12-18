import { HttpErrorResponse, HttpEventType } from '@angular/common/http';
import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import type { Subscription } from 'rxjs';
import { ChapterImportApi } from '../../../core/api/chapter-import-api.js';
import type {
  ImportChapter,
  ImportLimits,
  ImportLocalChapter,
  ImportSession,
  ImportSessionState,
  ImportWork,
} from '../../../core/api/chapter-import.models.js';
import { importable, working } from '../../../core/api/chapter-import.models.js';
import { errorMessage } from '../../../core/api/api-errors.js';

/** A translated message with its parameters, never a translated sentence. */
export interface ImportMessage {
  key: string;
  params?: Record<string, unknown>;
}

export type UploadState = 'queued' | 'uploading' | 'done' | 'failed' | 'cancelled';

/** One file of the upload as the screen shows it; [path] is the relative path sent with it. */
export interface UploadEntry {
  key: string;
  path: string;
  size: number;
  loaded: number;
  state: UploadState;
  error: ImportMessage | null;
}

/** A file picked by the user with the relative path it is uploaded under. */
export interface PickedFile {
  path: string;
  file: Blob & { size: number };
}

export type ImportStep = 'upload' | 'analysis' | 'review' | 'confirmation' | 'report';

/** The steps in order; a draft goes through the first three, the queue shows the last two. */
export const IMPORT_STEPS: readonly ImportStep[] = ['upload', 'analysis', 'review', 'confirmation', 'report'];

const STEP_OF: Record<ImportSessionState, ImportStep> = {
  UPLOADING: 'upload',
  ANALYZING: 'analysis',
  REVIEW: 'review',
  QUEUED: 'confirmation',
  APPLYING: 'confirmation',
  PAUSED: 'confirmation',
  DONE: 'report',
  CANCELLED: 'report',
  DISCARDED: 'upload',
};

/** The step a session is in; without a session the import is on the upload step. */
export const stepOf = (session: ImportSession | null): ImportStep => (session ? STEP_OF[session.state] : 'upload');

const PARALLEL_UPLOADS = 3;
const POLL_MILLIS = 1000;

const GIB = 1024 * 1024 * 1024;

/** Bytes as GiB with one decimal, for the messages of the shared pending space. */
const gib = (bytes: unknown) => (typeof bytes === 'number' ? Math.round((bytes / GIB) * 10) / 10 : 0);

/**
 * The message of a failed import request, with the published limit an upload exceeded. A refusal by
 * the shared pending space also says how much the caller's drafts and everything else take, in GiB.
 */
export function importError(error: unknown): ImportMessage {
  if (error instanceof HttpErrorResponse) {
    const body: unknown = error.error;

    if (body && typeof body === 'object' && 'code' in body && typeof body.code === 'string' && body.code.startsWith('IMPORT_')) {
      const limit = 'limit' in body && typeof body.limit === 'number' ? body.limit : null;

      if (body.code === 'IMPORT_PENDING_SPACE_FULL') {
        return {
          key: `imports.errors.${body.code}`,
          params: {
            limit: gib(limit),
            drafts: gib('draftBytes' in body ? body.draftBytes : 0),
            others: gib('otherBytes' in body ? body.otherBytes : 0),
          },
        };
      }

      return { key: `imports.errors.${body.code}`, params: limit === null ? {} : { limit } };
    }
  }

  return { key: errorMessage(error) };
}

/**
 * One chapter import on the import screen: a new draft or the session the address names (reloaded
 * from the server, so closing the browser resumes it), the files being uploaded with their progress,
 * and the review actions. A new import opens on the upload step: the draft is created on the server
 * with the first file, so nothing has to be started by hand. Every response is guarded by an operation token, so a late answer never replaces a newer
 * one; uploads, polling and requests stop when the screen goes away.
 */
@Injectable()
export class ChapterImportSession {
  private readonly api = inject(ChapterImportApi);

  private readonly sessionState = signal<ImportSession | null>(null);
  private readonly loadedState = signal(false);
  private readonly busyState = signal(false);
  private readonly errorState = signal<ImportMessage | null>(null);
  private readonly uploadsState = signal<readonly UploadEntry[]>([]);
  private readonly ignoredState = signal(0);
  private readonly worksState = signal<readonly ImportWork[]>([]);
  private readonly chaptersState = signal<ReadonlyMap<string, readonly ImportChapter[]>>(new Map());
  private readonly limitsState = signal<ImportLimits | null>(null);

  readonly session = this.sessionState.asReadonly();
  readonly loaded = this.loadedState.asReadonly();
  readonly busy = this.busyState.asReadonly();
  readonly error = this.errorState.asReadonly();
  readonly uploads = this.uploadsState.asReadonly();
  /** How many picked files the import does not accept and were left out. */
  readonly ignored = this.ignoredState.asReadonly();
  readonly works = this.worksState.asReadonly();
  readonly chapters = this.chaptersState.asReadonly();
  /** The published limits, from the session or, before one exists, from the server. */
  readonly limits = computed(() => this.sessionState()?.limits ?? this.limitsState());
  /** The session being uploaded to, if there is one yet. */
  readonly uploadSession = computed(() => {
    const session = this.sessionState();

    return session?.state === 'UPLOADING' ? session : null;
  });
  readonly step = computed<ImportStep>(() => stepOf(this.sessionState()));
  readonly uploading = computed(() => this.uploadsState().some((entry) => entry.state === 'queued' || entry.state === 'uploading'));

  private operation = 0;
  private poll: ReturnType<typeof setTimeout> | undefined;
  private destroyed = false;
  private sequence = 0;
  private readonly transfers = new Map<string, Subscription>();
  private readonly files = new Map<string, Blob>();
  private readonly reads = new AbortController();
  private readonly chapterRequests = new Set<string>();
  private creating: Promise<string | null> | undefined;

  constructor() {
    inject(DestroyRef).onDestroy(() => {
      this.destroyed = true;
      this.operation++;
      clearTimeout(this.poll);
      this.reads.abort();
      this.transfers.forEach((transfer) => transfer.unsubscribe());
      this.transfers.clear();
    });
  }

  /** Loads the session [id] names, or nothing for a new import, and the library works. */
  async load(id: string | null) {
    void this.api
      .limits(this.reads.signal)
      .then((limits) => this.limitsState.set(limits))
      .catch(() => undefined);

    if (id) {
      await this.run(() => this.api.session(id, this.reads.signal), { busy: false });
    }

    this.loadedState.set(true);
    void this.loadWorks();
  }

  async loadWorks() {
    try {
      this.worksState.set(await this.api.works(this.reads.signal));
    } catch (error) {
      if (!this.destroyed) {
        this.errorState.set(importError(error));
      }
    }
  }

  /** The chapters of a library work, loaded once per work. */
  loadChapters(libraryId: string) {
    if (this.chaptersState().has(libraryId) || this.chapterRequests.has(libraryId)) {
      return;
    }

    this.chapterRequests.add(libraryId);
    void this.api
      .chapters(libraryId, this.reads.signal)
      .then((chapters) => {
        if (!this.destroyed) {
          this.chaptersState.update((current) => new Map(current).set(libraryId, chapters));
        }
      })
      .catch((error: unknown) => {
        if (!this.destroyed) {
          this.errorState.set(importError(error));
        }
      })
      .finally(() => this.chapterRequests.delete(libraryId));
  }

  /**
   * Queues the picked files the import accepts and uploads them a few at a time. The first file
   * creates the draft on the server; if that fails, the files fail.
   */
  add(picked: readonly PickedFile[]) {
    const accepted = picked.filter((entry) => importable(entry.path));

    this.ignoredState.update((count) => count + picked.length - accepted.length);
    const entries = accepted.map((entry) => {
      const key = `upload-${++this.sequence}`;

      this.files.set(key, entry.file);

      return { key, path: entry.path, size: entry.file.size, loaded: 0, state: 'queued' as const, error: null };
    });

    this.uploadsState.update((current) => [...current, ...entries]);

    if (this.uploadSession()) {
      this.pump();

      return;
    }

    void this.created().then((id) => {
      if (id) {
        this.pump();

        return;
      }

      const error = this.errorState() ?? { key: 'errors.generic' };

      for (const entry of entries) {
        this.change(entry.key, (current) => (current.state === 'queued' ? { ...current, state: 'failed', error } : current));
      }
    });
  }

  /** The session uploads go to, created once however many files arrive meanwhile. */
  private created(): Promise<string | null> {
    return (this.creating ??= (async () => {
      await this.run(() => this.api.start());
      this.creating = undefined;

      return this.uploadSession()?.id ?? null;
    })());
  }

  /** Stops one file: a queued one never starts, a running transfer is aborted and the server keeps nothing. */
  cancel(key: string) {
    this.transfers.get(key)?.unsubscribe();
    this.transfers.delete(key);
    this.change(key, (entry) => (entry.state === 'queued' || entry.state === 'uploading' ? { ...entry, state: 'cancelled' } : entry));
    this.pump();
  }

  cancelAll() {
    for (const entry of this.uploadsState()) {
      this.cancel(entry.key);
    }
  }

  /** Sends a failed or cancelled file again; the files already uploaded are not sent twice. */
  retry(key: string) {
    const file = this.files.get(key);
    const entry = this.uploadsState().find((current) => current.key === key);

    if (!file || !entry || (entry.state !== 'failed' && entry.state !== 'cancelled')) {
      return;
    }

    this.uploadsState.update((entries) => entries.filter((current) => current.key !== key));
    this.files.delete(key);
    this.add([{ path: entry.path, file }]);
  }

  analyze() {
    const id = this.sessionState()?.id;

    return id ? this.run(() => this.api.analyze(id)) : Promise.resolve();
  }

  assign(itemIds: readonly string[], libraryId: string) {
    return this.review((id) => this.api.assign(id, [...itemIds], libraryId));
  }

  acceptSuggestions(itemIds: readonly string[]) {
    return this.review((id) => this.api.acceptSuggestions(id, [...itemIds]));
  }

  clear(itemIds: readonly string[]) {
    return this.review((id) => this.api.clear(id, [...itemIds]));
  }

  mark(itemIds: readonly string[], marked: boolean) {
    return this.review((id) => this.api.mark(id, [...itemIds], marked));
  }

  chooseChapter(itemId: string, libraryId: string, chapterId: string) {
    return this.review((id) => this.api.chooseChapter(id, itemId, libraryId, chapterId));
  }

  /** Imports [itemId] into a local chapter of [libraryId] numbered and named as given. */
  chooseLocal(itemId: string, libraryId: string, local: ImportLocalChapter) {
    return this.review((id) => this.api.chooseLocal(id, itemId, libraryId, local));
  }

  replaceExisting(replace: boolean) {
    return this.review((id) => this.api.replaceExisting(id, replace));
  }

  /** Puts the reviewed draft in the server queue; resolves whether it got there. */
  async confirm(replace: boolean): Promise<boolean> {
    await this.review((id) => this.api.confirm(id, replace));

    return this.errorState() === null && this.sessionState()?.state !== 'REVIEW';
  }

  /** Puts the finished import back in the queue with its failed chapters; resolves whether it went. */
  async retryFailed(): Promise<boolean> {
    const id = this.sessionState()?.id;

    if (!id) {
      return false;
    }

    await this.run(async () => {
      await this.api.retry(id);

      return this.api.session(id, this.reads.signal);
    });

    return this.errorState() === null;
  }

  /** Discards the draft: its files are deleted on the server and no download is created. */
  async discard() {
    const id = this.sessionState()?.id;

    if (!id) {
      return;
    }

    this.cancelAll();
    this.files.clear();
    await this.run(async () => {
      await this.api.discard(id);

      return null;
    });
    this.uploadsState.set([]);
    this.ignoredState.set(0);
  }

  private review(action: (id: string) => Promise<ImportSession>) {
    const id = this.sessionState()?.id;

    return id ? this.run(() => action(id)) : Promise.resolve();
  }

  /** Runs one request that answers with the session; only the newest request publishes its answer. */
  private async run(action: () => Promise<ImportSession | null>, options: { busy: boolean } = { busy: true }) {
    const token = ++this.operation;

    clearTimeout(this.poll);
    this.errorState.set(null);
    this.busyState.set(options.busy);

    try {
      const session = await action();

      if (token === this.operation) {
        this.publish(session);
      }
    } catch (error) {
      if (token === this.operation && !this.destroyed) {
        this.errorState.set(importError(error));
        this.follow();
      }
    } finally {
      if (token === this.operation) {
        this.busyState.set(false);
      }
    }
  }

  private publish(session: ImportSession | null) {
    if (this.destroyed) {
      return;
    }

    this.sessionState.set(session);
    this.follow();
  }

  /** While the server analyzes or applies, the session is read again until it leaves that step. */
  private follow() {
    clearTimeout(this.poll);
    const session = this.sessionState();

    if (!session || !working(session.state) || this.destroyed) {
      return;
    }

    const token = this.operation;

    this.poll = setTimeout(() => {
      void this.api
        .session(session.id, this.reads.signal)
        .then((next) => {
          if (token === this.operation) {
            this.publish(next);
          }
        })
        .catch((error: unknown) => {
          if (token === this.operation && !this.destroyed) {
            this.errorState.set(importError(error));
            this.follow();
          }
        });
    }, POLL_MILLIS);
  }

  private pump() {
    const id = this.uploadSession()?.id;

    if (!id || this.destroyed) {
      return;
    }

    let running = this.uploadsState().filter((entry) => entry.state === 'uploading').length;

    for (const entry of this.uploadsState()) {
      if (running >= PARALLEL_UPLOADS) {
        break;
      }

      const file = this.files.get(entry.key);

      if (entry.state !== 'queued' || !file) {
        continue;
      }

      running++;
      this.change(entry.key, (current) => ({ ...current, state: 'uploading' }));
      this.transfers.set(
        entry.key,
        this.api.upload(id, entry.path, file).subscribe({
          next: (event) => {
            if (event.type === HttpEventType.UploadProgress) {
              this.change(entry.key, (current) => ({ ...current, loaded: event.loaded }));
            } else if (event.type === HttpEventType.Response) {
              this.change(entry.key, (current) => ({ ...current, loaded: current.size, state: 'done' }));
            }
          },
          error: (error: unknown) => {
            this.change(entry.key, (current) => ({ ...current, state: 'failed', error: importError(error) }));
            this.settle(entry.key);
          },
          complete: () => this.settle(entry.key),
        }),
      );
    }
  }

  /** A transfer ended: the next queued file starts, and the counters refresh once all ended. */
  private settle(key: string) {
    this.transfers.delete(key);

    if (this.uploadsState().find((entry) => entry.key === key)?.state === 'done') {
      this.files.delete(key);
    }

    this.pump();

    if (!this.uploading()) {
      const id = this.sessionState()?.id;

      if (id) {
        void this.run(() => this.api.session(id, this.reads.signal), { busy: false });
      }
    }
  }

  private change(key: string, update: (entry: UploadEntry) => UploadEntry) {
    this.uploadsState.update((entries) => entries.map((entry) => (entry.key === key ? update(entry) : entry)));
  }
}
