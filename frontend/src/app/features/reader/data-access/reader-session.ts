import { HttpErrorResponse } from '@angular/common/http';
import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { errorCodeMessage, errorMessage, pausedUntil } from '../../../core/api/api-errors.js';
import { ReaderApi } from '../../../core/api/reader-api.js';
import { ReaderPreferencesApi } from '../../../core/api/reader-preferences-api.js';
import { DEFAULT_READER_OPTIONS } from '../../../core/api/reader.models.js';
import { looksLikeWebtoon } from '../reader-layout.js';
import { resumeIndex } from '../reading-position.js';
import { NAVIGATION_PROTOCOL, effectiveOnlineConcurrency } from './online-concurrency.js';
import type {
  ChapterIdentity,
  ReaderChapter,
  ReaderDisplayMode,
  ReaderErrorBody,
  ReaderOptions,
  ReaderVerification,
} from '../../../core/api/reader.models.js';

export type ReaderStatus = 'idle' | 'loading' | 'ready' | 'unavailable' | 'verification' | 'error';

/**
 * One chapter open in the reader. Every chapter change starts a new visit: late responses of the
 * previous one never replace data, and its transfers are cancelled. Downloaded images are served
 * by address (the browser caches them by hash); online images are fetched for the window the viewer
 * asks for, at most the chapter's online limit at a time (4 over HTTP/1.1). A transfer whose image
 * leaves the window continues and its image is kept for the visit; it is aborted, and the server
 * told, only when an image inside the window needs its slot, farthest from the current page first.
 * An expired reading is obtained again without an error; a verification keeps the
 * interrupted request pending until it is resolved or the user tries again.
 */
@Injectable()
export class ReaderSession {
  private readonly api = inject(ReaderApi);
  private readonly preferencesApi = inject(ReaderPreferencesApi);
  private readonly protocol = inject(NAVIGATION_PROTOCOL);

  private readonly chapterState = signal<ReaderChapter | null>(null);
  private readonly statusState = signal<ReaderStatus>('idle');
  private readonly errorState = signal('');
  private readonly limitedUntilState = signal<number | null>(null);
  private readonly reasonState = signal<string | null>(null);
  private readonly verificationState = signal<ReaderVerification | null>(null);
  private readonly optionsState = signal<ReaderOptions>(DEFAULT_READER_OPTIONS);
  /** Set once this visit's pages, or a previous chapter of the work, looked like a strip; it never reverts within the work. */
  private readonly detectedWebtoon = signal(false);
  private readonly customizedState = signal(false);
  private readonly preferencesSavingState = signal(false);
  private readonly preferencesErrorState = signal('');
  private readonly sizesState = signal<ReadonlyMap<number, { width: number; height: number }>>(new Map());
  private readonly sourcesState = signal<ReadonlyMap<number, string>>(new Map());
  private readonly failedState = signal<ReadonlySet<number>>(new Set());
  private readonly loadedState = signal<ReadonlySet<number>>(new Set());
  private readonly startState = signal<{ visit: number; index: number }>({ visit: 0, index: 0 });

  readonly chapter = this.chapterState.asReadonly();
  readonly status = this.statusState.asReadonly();
  /** Translation key of the last failure. */
  readonly error = this.errorState.asReadonly();
  /** When the site accepts another attempt, while it makes its visitors wait (epoch milliseconds). */
  readonly limitedUntil = this.limitedUntilState.asReadonly();
  /** Why the chapter cannot be read (`SOURCE_UNAVAILABLE`, `CATALOG_EXPIRED`...). */
  readonly unavailableReason = this.reasonState.asReadonly();
  readonly verification = this.verificationState.asReadonly();
  readonly options = this.optionsState.asReadonly();
  readonly customized = this.customizedState.asReadonly();
  readonly preferencesSaving = this.preferencesSavingState.asReadonly();
  readonly preferencesError = this.preferencesErrorState.asReadonly();
  /** Image sizes: from the server for downloaded chapters, measured on load for online ones. */
  readonly sizes = computed(() => {
    const measured = this.sizesState();
    const images = this.chapterState()?.images ?? [];

    return images.map(
      (image) => measured.get(image.index) ?? (image.width && image.height ? { width: image.width, height: image.height } : null),
    );
  });
  readonly mode = computed<ReaderDisplayMode>(() => {
    const { mode } = this.options();

    if (mode !== 'automatic') {
      return mode;
    }

    return this.detectedWebtoon() || this.looksLikeWebtoon() ? 'vertical' : 'paged';
  });
  /** Address of each image ready to show. */
  readonly sources = this.sourcesState.asReadonly();
  readonly failed = this.failedState.asReadonly();
  /** Images the browser finished loading in this visit; only these count as displayed. */
  readonly loaded = this.loadedState.asReadonly();
  /**
   * The visit and the 0-based image it opens at: the explicit `?image=`, else the saved partial
   * position, else the first image. Set before the chapter is shown, once per visit.
   */
  readonly start = this.startState.asReadonly();

  private identity: ChapterIdentity | undefined;
  private visit = 0;
  private controller: AbortController | undefined;
  private visitId: string | undefined;
  private confirmed: ReaderOptions = DEFAULT_READER_OPTIONS;
  private saveToken = 0;
  private preferencesLoading?: Promise<void>;
  private wanted: number[] = [];
  private readonly inFlight = new Map<number, AbortController>();
  private readonly objectUrls = new Set<string>();
  private pendingImage: number | undefined;
  private reloads = 0;
  private reloading: Promise<boolean> | undefined;
  private requested: number | null = null;
  private started = false;

  constructor() {
    inject(DestroyRef, { optional: true })?.onDestroy(() => this.release());
  }

  /**
   * Opens a chapter by identity with its effective preferences; a new identity is a new visit.
   * [requested] is the 0-based image of an explicit `?image=`, which wins over saved progress.
   */
  async open(identity: ChapterIdentity, requested: number | null = null): Promise<void> {
    const sameWork = this.identity?.sourceId === identity.sourceId && this.identity.mangaId === identity.mangaId;

    this.detectedWebtoon.set(sameWork && this.options().mode === 'automatic' && this.mode() === 'vertical');

    if (!sameWork) {
      this.saveToken++;
      this.accept({ ...DEFAULT_READER_OPTIONS, customized: false });
      this.preferencesSavingState.set(false);
      this.preferencesErrorState.set('');
    }

    this.release();
    this.identity = identity;
    this.requested = requested;
    this.started = false;
    const token = this.visit;

    this.visitId = Array.from(crypto.getRandomValues(new Uint8Array(16)), (byte) => byte.toString(16).padStart(2, '0')).join('');
    this.controller = new AbortController();
    this.chapterState.set(null);
    this.verificationState.set(null);
    this.reasonState.set(null);
    this.errorState.set('');
    this.limitedUntilState.set(null);
    this.statusState.set('loading');
    this.reloads = 0;
    this.preferencesLoading = this.loadPreferences(identity, token);
    await this.loadChapter(token);
  }

  /** Continues the request a resolved verification interrupted. */
  async continueAfterVerification(): Promise<void> {
    await this.resume();
  }

  /** Manual new attempt after a failure, an expired or a cancelled verification. */
  async retry(): Promise<void> {
    await this.resume();
  }

  /** The images the viewer needs now, nearest first; online images outside it are not requested. */
  want(indexes: readonly number[]): void {
    const chapter = this.chapterState();

    if (!chapter || !this.visitId) {
      return;
    }

    const valid = indexes.filter((index) => index >= 0 && index < chapter.images.length);

    if (chapter.origin === 'downloaded') {
      const sources = new Map(this.sourcesState());
      let changed = false;

      for (const index of valid) {
        if (!sources.has(index)) {
          sources.set(index, this.api.imageUrl(chapter.readingId, index));
          changed = true;
        }
      }

      if (changed) {
        this.sourcesState.set(sources);
      }

      return;
    }

    this.wanted = valid;
    this.pump();
  }

  /** Records the size of an image measured by the browser. */
  measure(index: number, width: number, height: number): void {
    const known = this.sizesState().get(index);

    if (width > 0 && height > 0 && (known?.width !== width || known.height !== height)) {
      this.sizesState.update((sizes) => new Map(sizes).set(index, { width, height }));
      this.detectWebtoon();
    }

    if (width > 0 && height > 0 && !this.loadedState().has(index)) {
      this.loadedState.update((loaded) => new Set(loaded).add(index));
    }
  }

  /**
   * An image failed to load. For a downloaded chapter the reading may have expired or its files
   * changed, so the page list is obtained again; online bytes were already checked by the server,
   * so only that image is marked as failed.
   */
  async imageFailed(index: number): Promise<void> {
    const token = this.visit;

    if (this.chapterState()?.origin === 'downloaded' && (await this.reload(token))) {
      return;
    }

    if (token === this.visit) {
      this.failedState.update((failed) => new Set(failed).add(index));
    }
  }

  /** Applies options at once and saves them as this work's customization; a failure restores the confirmed ones. */
  async customize(patch: Partial<ReaderOptions>): Promise<void> {
    const identity = this.identity;

    if (!identity) {
      return;
    }

    const next = { ...this.optionsState(), ...patch };
    const token = ++this.saveToken;

    this.optionsState.set(next);
    this.preferencesSavingState.set(true);
    this.preferencesErrorState.set('');

    try {
      const saved = await this.preferencesApi.customize(identity.sourceId, identity.mangaId, next);

      if (token === this.saveToken) {
        this.accept(saved);
      }
    } catch (error) {
      if (token === this.saveToken) {
        this.optionsState.set(this.confirmed);
        this.preferencesErrorState.set(errorMessage(error));
      }
    } finally {
      if (token === this.saveToken) {
        this.preferencesSavingState.set(false);
      }
    }
  }

  /** Deletes this work's customization; the work follows the user's default again. */
  async useDefault(): Promise<void> {
    const identity = this.identity;

    if (!identity) {
      return;
    }

    const token = ++this.saveToken;

    this.preferencesSavingState.set(true);
    this.preferencesErrorState.set('');

    try {
      const value = await this.preferencesApi.useDefault(identity.sourceId, identity.mangaId);

      if (token === this.saveToken) {
        this.accept(value);
      }
    } catch (error) {
      if (token === this.saveToken) {
        this.preferencesErrorState.set(errorMessage(error));
      }
    } finally {
      if (token === this.saveToken) {
        this.preferencesSavingState.set(false);
      }
    }
  }

  /** Cancels every transfer of the visit and releases its object URLs. */
  release(): void {
    const visitId = this.clearVisit();

    if (visitId) {
      void this.api.abandonVisit(visitId);
    }
  }

  leave(): void {
    void this.api.close(this.clearVisit());
  }

  closeOnUnload(navigator: Navigator | undefined): void {
    this.api.closeOnUnload(navigator, this.clearVisit());
  }

  /** The browser restored a page it previously hid and whose visit was cancelled. */
  restore(index: number): void {
    if (!this.visitId && this.identity) {
      void this.open(this.identity, index);
    }
  }

  private clearVisit(): string | undefined {
    const visitId = this.visitId;

    this.visitId = undefined;
    this.visit++;
    this.controller?.abort();
    this.controller = undefined;
    this.reloading = undefined;

    for (const transfer of this.inFlight.values()) {
      transfer.abort();
    }

    this.inFlight.clear();
    this.wanted = [];
    this.pendingImage = undefined;
    this.revokeAll();
    this.sourcesState.set(new Map());
    this.sizesState.set(new Map());
    this.failedState.set(new Set());
    this.loadedState.set(new Set());

    return visitId;
  }

  private looksLikeWebtoon(): boolean {
    return looksLikeWebtoon(this.chapterState()?.images ?? [], this.sizes());
  }

  /** Keeps a detected strip: more measured pages never turn the chapter back into pages. */
  private detectWebtoon() {
    if (!this.detectedWebtoon() && this.looksLikeWebtoon()) {
      this.detectedWebtoon.set(true);
    }
  }

  private accept(value: ReaderOptions & { customized: boolean }) {
    const options = {
      mode: value.mode,
      direction: value.direction,
      doublePage: value.doublePage,
      doublePageStart: value.doublePageStart,
      fit: value.fit,
    };

    this.confirmed = options;
    this.optionsState.set(options);
    this.customizedState.set(value.customized);
  }

  private async loadPreferences(identity: ChapterIdentity, token: number) {
    const saveToken = this.saveToken;
    const saving = this.preferencesSaving();

    try {
      const value = await this.preferencesApi.effective(identity.sourceId, identity.mangaId, this.controller?.signal);

      if (token === this.visit && !saving && saveToken === this.saveToken) {
        this.accept(value);
      }
    } catch {
      // The reader still opens with the built-in defaults; saving later reports its own error.
    }
  }

  private async loadChapter(token: number): Promise<boolean> {
    const identity = this.identity;
    const visitId = this.visitId;

    if (!identity || !visitId || token !== this.visit) {
      return false;
    }

    try {
      const [chapter] = await Promise.all([this.api.chapter(identity, this.controller?.signal, visitId), this.preferencesLoading]);

      if (token !== this.visit) {
        return false;
      }

      const previous = this.chapterState();

      if (previous?.origin === 'online' || previous?.readingId !== chapter.readingId) {
        this.revokeAll();
        this.sourcesState.set(new Map());
        this.loadedState.set(new Set());
      }

      if (!this.started) {
        this.started = true;
        this.startState.set({ visit: token, index: resumeIndex(chapter.images, chapter.progress, this.requested) });
      }

      this.chapterState.set(chapter);
      this.detectWebtoon();
      this.verificationState.set(null);
      this.statusState.set('ready');

      return true;
    } catch (error) {
      if (token === this.visit) {
        this.fail(error);
      }

      return false;
    }
  }

  /** Obtains the page list again (an expired reading) once per visit and keeps the position. */
  private reload(token: number): Promise<boolean> {
    if (token !== this.visit || this.reloads >= 3) {
      return Promise.resolve(false);
    }

    this.reloading ??= (async () => {
      this.reloads++;

      try {
        return await this.loadChapter(token);
      } finally {
        if (token === this.visit) {
          this.reloading = undefined;
        }
      }
    })();

    return this.reloading;
  }

  private async resume() {
    const token = this.visit;

    this.errorState.set('');
    this.limitedUntilState.set(null);

    if (!this.chapterState()) {
      this.statusState.set('loading');
      await this.loadChapter(token);

      return;
    }

    this.verificationState.set(null);
    this.statusState.set('ready');

    if (this.pendingImage !== undefined) {
      this.failedState.update((failed) => {
        const next = new Set(failed);

        next.delete(this.pendingImage!);

        return next;
      });
      this.pendingImage = undefined;
    }

    this.failedState.set(new Set());
    this.pump();
  }

  /**
   * Fetches the wanted online images in order, up to the online limit. Transfers outside the window
   * keep their slot until an image of the window needs it: then the one farthest from the current
   * page (the first wanted image) is abandoned.
   */
  private pump() {
    const chapter = this.chapterState();

    if (!this.visitId || !chapter || chapter.origin !== 'online' || this.statusState() !== 'ready') {
      return;
    }

    const limit = effectiveOnlineConcurrency(chapter.onlineConcurrency, this.protocol());
    const current = this.wanted[0] ?? 0;
    const outside = [...this.inFlight.keys()]
      .filter((index) => !this.wanted.includes(index))
      .sort((a, b) => Math.abs(b - current) - Math.abs(a - current));
    let free = limit - this.inFlight.size;

    for (const index of this.wanted) {
      if (this.sourcesState().has(index) || this.inFlight.has(index) || this.failedState().has(index)) {
        continue;
      }

      while (free <= 0 && outside.length > 0) {
        this.abandon(outside.shift()!);
        free++;
      }

      if (free <= 0) {
        break;
      }

      void this.download(chapter, index, this.visit);
      free--;
    }
  }

  private async download(chapter: ReaderChapter, index: number, token: number) {
    const transfer = new AbortController();

    this.inFlight.set(index, transfer);

    try {
      const blob = await this.api.image(chapter.readingId, index, transfer.signal);

      if (token !== this.visit || this.chapterState()?.readingId !== chapter.readingId) {
        return;
      }

      const url = URL.createObjectURL(blob);

      this.objectUrls.add(url);
      this.sourcesState.update((sources) => new Map(sources).set(index, url));
    } catch (error) {
      if (token !== this.visit || transfer.signal.aborted) {
        return;
      }

      const body = await blobError(error);

      if (token !== this.visit) {
        return;
      }

      if (body?.code === 'READING_EXPIRED') {
        this.inFlight.delete(index);

        if (await this.reload(token)) {
          return;
        }
      } else if (body?.code === 'VERIFICATION_REQUIRED') {
        this.pendingImage = index;
        this.verificationState.set(body.verification ?? null);
        this.statusState.set('verification');

        return;
      }

      const limited = body?.code === 'SOURCE_LIMITED';

      this.failedState.update((failed) => new Set(failed).add(index));
      this.errorState.set(limited ? errorCodeMessage(body.code) : errorMessage(error));
      this.limitedUntilState.set(limited ? (body.pausedUntil ?? null) : null);
    } finally {
      if (this.inFlight.get(index) === transfer) {
        this.inFlight.delete(index);
      }

      if (token === this.visit) {
        this.pump();
      }
    }
  }

  /**
   * Aborts the transfer of an online image and tells the server, which otherwise keeps fetching an
   * image that is not ready yet.
   */
  private abandon(index: number) {
    const transfer = this.inFlight.get(index);
    const chapter = this.chapterState();

    if (!transfer) {
      return;
    }

    transfer.abort();
    this.inFlight.delete(index);

    if (chapter?.origin === 'online') {
      void this.api.abandonImage(chapter.readingId, index);
    }
  }

  private fail(error: unknown) {
    const body = readerError(error);

    if (body?.code === 'VERIFICATION_REQUIRED') {
      this.verificationState.set(body.verification ?? null);
      this.statusState.set('verification');
    } else if (body?.code === 'CHAPTER_UNAVAILABLE') {
      this.reasonState.set(body.reason ?? null);
      this.statusState.set('unavailable');
    } else {
      this.errorState.set(errorMessage(error));
      this.limitedUntilState.set(body?.code === 'SOURCE_LIMITED' ? pausedUntil(error) : null);
      this.statusState.set('error');
    }
  }

  private revokeAll() {
    for (const url of this.objectUrls) {
      URL.revokeObjectURL(url);
    }

    this.objectUrls.clear();
  }
}

/** The reader error body of a failed request, if it has one. */
export function readerError(error: unknown): ReaderErrorBody | undefined {
  if (error instanceof HttpErrorResponse && error.error && typeof error.error === 'object' && 'code' in error.error) {
    return error.error as ReaderErrorBody;
  }

  return undefined;
}

/** Image requests answer errors as blobs: their JSON body is read from it. */
async function blobError(error: unknown): Promise<ReaderErrorBody | undefined> {
  if (error instanceof HttpErrorResponse && error.error instanceof Blob) {
    try {
      const body: unknown = JSON.parse(await error.error.text());

      return body && typeof body === 'object' && 'code' in body ? (body as ReaderErrorBody) : undefined;
    } catch {
      return undefined;
    }
  }

  return readerError(error);
}
