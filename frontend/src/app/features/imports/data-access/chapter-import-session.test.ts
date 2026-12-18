import '@angular/compiler';
import { HttpErrorResponse, HttpEventType, HttpResponse, type HttpEvent } from '@angular/common/http';
import { Injector } from '@angular/core';
import { Subject } from 'rxjs';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { ChapterImportApi } from '../../../core/api/chapter-import-api.js';
import type { ImportSession, ImportUpload } from '../../../core/api/chapter-import.models.js';
import { importable } from '../../../core/api/chapter-import.models.js';
import { ChapterImportSession, importError, stepOf } from './chapter-import-session.js';

const session = (id: string, state: ImportSession['state'] = 'UPLOADING', uploadedFiles = 0): ImportSession => ({
  id,
  state,
  replaceExisting: false,
  uploadedFiles,
  uploadedBytes: 0,
  createdAt: 1,
  updatedAt: 1,
  expiresAt: 2,
  limits: { maxFileBytes: 10, maxSessionBytes: 100, maxFiles: 5, maxItems: 5, expiryMillis: 1000, maxPendingBytes: 1000 },
  blockers: [],
  items: [],
  works: {},
});

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => (resolve = done));

  return { promise, resolve };
}

function harness(api: Partial<Record<keyof ChapterImportApi, unknown>>) {
  const injector = Injector.create({
    providers: [
      ChapterImportSession,
      { provide: ChapterImportApi, useValue: { works: vi.fn(async () => []), limits: vi.fn(async () => session('x').limits), ...api } },
    ],
  });

  return { injector, imports: injector.get(ChapterImportSession) };
}

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

it('keeps the newest answer when an older request resolves late', async () => {
  const current = deferred<ImportSession>();
  const { injector, imports } = harness({
    session: vi.fn(() => current.promise),
    start: vi.fn(async () => session('new')),
    upload: vi.fn(() => new Subject<HttpEvent<ImportUpload>>()),
  });

  try {
    const loading = imports.load('old');

    imports.add([{ path: 'a.cbz', file: new Blob([new Uint8Array(1)]) }]);
    await vi.runAllTimersAsync();
    expect(imports.session()?.id).toBe('new');
    current.resolve(session('old', 'REVIEW'));
    await loading;
    expect(imports.session()?.id).toBe('new');
    expect(imports.loaded()).toBe(true);
  } finally {
    injector.destroy();
  }
});

it('opens on the upload step and creates the session with the first files, once', async () => {
  const start = vi.fn(async () => session('created'));
  const upload = vi.fn(() => new Subject<HttpEvent<ImportUpload>>());
  const opened = vi.fn();
  const { injector, imports } = harness({ session: opened, start, upload });

  try {
    await imports.load(null);
    expect(opened).not.toHaveBeenCalled();
    expect(imports.step()).toBe('upload');
    expect(imports.limits()?.maxFiles).toBe(5);
    expect(start).not.toHaveBeenCalled();
    imports.add([{ path: 'a.cbz', file: new Blob([new Uint8Array(1)]) }]);
    imports.add([{ path: 'b.cbz', file: new Blob([new Uint8Array(1)]) }]);
    await vi.runAllTimersAsync();
    expect(start).toHaveBeenCalledTimes(1);
    expect(upload).toHaveBeenCalledTimes(2);
    expect(upload.mock.calls.map((call) => (call as unknown[])[0])).toEqual(['created', 'created']);
  } finally {
    injector.destroy();
  }
});

it('maps every state to its step and opens the session the address names', async () => {
  const opened = vi.fn(async () => session('done', 'DONE'));
  const { injector, imports } = harness({ session: opened });

  try {
    const states: ImportSession['state'][] = ['ANALYZING', 'REVIEW', 'QUEUED', 'APPLYING', 'PAUSED', 'DONE', 'CANCELLED'];

    expect([...states.map((state) => stepOf(session('s', state))), stepOf(null)]).toEqual([
      'analysis',
      'review',
      'confirmation',
      'confirmation',
      'confirmation',
      'report',
      'report',
      'upload',
    ]);
    await imports.load('done');
    expect(opened).toHaveBeenCalledWith('done', expect.anything());
    expect(imports.step()).toBe('report');
  } finally {
    injector.destroy();
  }
});

it('uploads a few files at a time with progress, cancels one and leaves out what the import does not accept', async () => {
  const transfers = new Map<string, Subject<HttpEvent<ImportUpload>>>();
  const upload = vi.fn((_id: string, path: string) => {
    const transfer = new Subject<HttpEvent<ImportUpload>>();

    transfers.set(path, transfer);

    return transfer.asObservable();
  });
  const { injector, imports } = harness({
    upload,
    session: vi.fn(async () => session('s', 'UPLOADING', 4)),
  });

  try {
    await imports.load('s');
    const file = (size: number) => new Blob([new Uint8Array(size)]);

    imports.add([
      { path: 'Obra/Cap 1/1.png', file: file(4) },
      { path: 'Obra/Cap 1/notes.txt', file: file(1) },
      { path: 'loose.png', file: file(1) },
      { path: 'a.cbz', file: file(4) },
      { path: 'b.cbz', file: file(4) },
      { path: 'c.cbz', file: file(4) },
    ]);
    expect(imports.ignored()).toBe(2);
    expect(upload).toHaveBeenCalledTimes(3);
    expect(imports.uploads().map((entry) => entry.state)).toEqual(['uploading', 'uploading', 'uploading', 'queued']);

    transfers.get('a.cbz')!.next({ type: HttpEventType.UploadProgress, loaded: 2, total: 4 });
    expect(imports.uploads().find((entry) => entry.path === 'a.cbz')?.loaded).toBe(2);

    // Cancelling a running file aborts it and lets the queued one start.
    const key = imports.uploads().find((entry) => entry.path === 'a.cbz')!.key;

    imports.cancel(key);
    expect(transfers.get('a.cbz')!.observed).toBe(false);
    expect(imports.uploads().find((entry) => entry.path === 'a.cbz')?.state).toBe('cancelled');
    expect(upload).toHaveBeenCalledTimes(4);

    for (const path of ['Obra/Cap 1/1.png', 'b.cbz', 'c.cbz']) {
      transfers.get(path)!.next(new HttpResponse({ body: { path, bytes: 4, replaced: false } }));
      transfers.get(path)!.complete();
    }

    await vi.runAllTimersAsync();
    expect(imports.uploading()).toBe(false);
    expect(imports.session()?.uploadedFiles).toBe(4);

    // A cancelled file can be sent again.
    imports.retry(key);
    expect(upload).toHaveBeenCalledTimes(5);
  } finally {
    injector.destroy();
  }
});

it('follows the analysis until the review is ready and stops when the screen goes away', async () => {
  const read = vi
    .fn()
    .mockResolvedValueOnce(session('s', 'UPLOADING', 1))
    .mockResolvedValueOnce(session('s', 'ANALYZING'))
    .mockResolvedValueOnce(session('s', 'REVIEW'));
  const { injector, imports } = harness({
    analyze: vi.fn(async () => session('s', 'ANALYZING')),
    session: read,
  });

  await imports.load('s');
  await imports.analyze();
  expect(imports.session()?.state).toBe('ANALYZING');
  await vi.advanceTimersByTimeAsync(1000);
  expect(imports.session()?.state).toBe('ANALYZING');
  await vi.advanceTimersByTimeAsync(1000);
  expect(imports.session()?.state).toBe('REVIEW');
  expect(read).toHaveBeenCalledTimes(3);
  injector.destroy();
  await vi.advanceTimersByTimeAsync(5000);
  expect(read).toHaveBeenCalledTimes(3);
});

it('translates import errors with the published limit and accepts only importable paths', () => {
  const tooMany = new HttpErrorResponse({ status: 413, error: { code: 'IMPORT_TOO_MANY_FILES', limit: 5 } });

  expect(importError(tooMany)).toEqual({ key: 'imports.errors.IMPORT_TOO_MANY_FILES', params: { limit: 5 } });
  const gib = 1024 * 1024 * 1024;
  const full = new HttpErrorResponse({
    status: 413,
    error: { code: 'IMPORT_PENDING_SPACE_FULL', limit: 100 * gib, draftBytes: 1.5 * gib, otherBytes: 98.5 * gib },
  });

  expect(importError(full)).toEqual({ key: 'imports.errors.IMPORT_PENDING_SPACE_FULL', params: { limit: 100, drafts: 1.5, others: 98.5 } });
  expect(importError(new HttpErrorResponse({ status: 0 })).key).toBe('errors.connection');
  expect(importable('Cap 1.cbz')).toBe(true);
  expect(importable('Obra/Cap 1/001.JPG')).toBe(true);
  expect(importable('Obra/Cap 1/ComicInfo.xml')).toBe(true);
  expect(importable('Obra/Cap 1/.nomedia')).toBe(false);
  expect(importable('001.jpg')).toBe(false);
});
