import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector } from '@angular/core';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { MihonApi } from '../../../core/api/mihon-api.js';
import type { MihonSession, MihonWork } from '../../../core/api/mihon.models.js';
import { MihonImportSession, mihonStep, pendingWorks } from './mihon-import-session.js';

const work = (key: number, state: MihonWork['state'], reason: string | null = null): MihonWork => ({
  key,
  upstreamSource: '1',
  title: `Work ${key}`,
  state,
  reason,
  target: state === 'MATCHED' ? { sourceId: 's', mangaId: `m${key}`, libraryId: `lib-${key}`, title: `Target ${key}` } : null,
  manual: false,
  categories: [],
  chapters: 0,
  chaptersRead: 0,
  links: [],
  result: null,
});

const session = (state: MihonSession['state'], works: MihonWork[] = []): MihonSession => ({
  id: 'session-1',
  kind: 'personal',
  state,
  createdAt: 1,
  updatedAt: 1,
  expiresAt: 2,
  ignored: {},
  sources: [],
  works,
  credentials: [],
});

function harness(api: Partial<Record<keyof MihonApi, unknown>>) {
  const injector = Injector.create({ providers: [MihonImportSession, { provide: MihonApi, useValue: api }] });

  return { injector, imports: injector.get(MihonImportSession) };
}

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

it('maps each session state to its step and finds the works still pending', () => {
  expect(mihonStep(null)).toBe('upload');
  expect(mihonStep(session('CONVERTING'))).toBe('converting');
  expect(mihonStep(session('REVIEW'))).toBe('review');
  expect(mihonStep(session('APPLYING'))).toBe('applying');
  expect(mihonStep(session('REPORTED'))).toBe('report');
  expect(pendingWorks([work(0, 'MATCHED'), work(1, 'PENDING', 'NOT_IN_CATALOG'), work(2, 'SKIPPED')]).map((item) => item.key)).toEqual([1]);
});

it('resumes the caller session of its kind and follows the conversion until the review', async () => {
  const converting = session('CONVERTING', [work(0, 'PENDING')]);
  const review = session('REVIEW', [work(0, 'MATCHED'), work(1, 'PENDING', 'NOT_IN_CATALOG')]);
  const current = vi.fn(async () => converting);
  const read = vi.fn(async () => review);
  const { injector, imports } = harness({ current, session: read });

  try {
    await imports.load('personal');
    expect(current).toHaveBeenCalledWith('personal');
    expect(imports.step()).toBe('converting');
    await vi.advanceTimersByTimeAsync(1000);
    expect(read).toHaveBeenCalledWith('personal', 'session-1');
    expect(imports.step()).toBe('review');
    expect(imports.pending().map((item) => item.key)).toEqual([1]);
    // Once in review, polling stops.
    await vi.advanceTimersByTimeAsync(5000);
    expect(read).toHaveBeenCalledTimes(1);
  } finally {
    injector.destroy();
  }
});

it.each(['personal', 'server'] as const)('cancels a %s analysis and ignores a late review', async (kind) => {
  const progress = Promise.withResolvers<MihonSession>();
  const cancellation = Promise.withResolvers<void>();
  const discard = vi.fn(() => cancellation.promise);
  const start = vi.fn(async () => ({ ...session('CONVERTING'), kind, id: 'session-2' }));
  const read = vi.fn(() => progress.promise);
  const { injector, imports } = harness({
    current: vi.fn(async () => ({ ...session('CONVERTING'), kind })),
    session: read,
    discard,
    start,
  });

  try {
    await imports.load(kind);
    await vi.advanceTimersByTimeAsync(1000);
    expect(read).toHaveBeenCalledWith(kind, 'session-1');
    const pending = imports.discard(true);

    expect(discard).toHaveBeenCalledWith(kind, 'session-1', true);
    expect(imports.busy()).toBe(true);

    cancellation.resolve();
    await pending;
    progress.resolve({ ...session('REVIEW'), kind });
    await vi.advanceTimersByTimeAsync(1000);
    expect(read).toHaveBeenCalledTimes(1);
    expect(imports.step()).toBe('upload');
    expect(imports.busy()).toBe(false);

    await imports.start(new Blob());
    expect(imports.session()?.id).toBe('session-2');
  } finally {
    injector.destroy();
  }
});

it('can cancel analysis started again from the review', async () => {
  const discard = vi.fn(async () => undefined);
  const { injector, imports } = harness({
    current: vi.fn(async () => session('REVIEW')),
    resolve: vi.fn(async () => session('CONVERTING')),
    discard,
  });

  try {
    await imports.load('personal');
    await imports.resolve();
    expect(imports.step()).toBe('converting');
    await imports.discard(true);
    expect(discard).toHaveBeenCalledWith('personal', 'session-1', true);
    expect(imports.step()).toBe('upload');
  } finally {
    injector.destroy();
  }
});

it('keeps the error and resumes tracking when another tab already confirmed the review', async () => {
  const refused = new HttpErrorResponse({ status: 409, error: { code: 'MIHON_INVALID_STATE' } });
  const current = vi.fn().mockResolvedValueOnce(session('CONVERTING')).mockResolvedValueOnce(session('APPLYING'));
  const read = vi.fn(async () => session('REPORTED'));
  const { injector, imports } = harness({
    current,
    session: read,
    discard: vi.fn().mockRejectedValue(refused),
  });

  try {
    await imports.load('personal');
    await imports.discard(true);
    expect(current).toHaveBeenCalledTimes(2);
    expect(imports.error()).toBe('mihon.errors.MIHON_INVALID_STATE');
    expect(imports.step()).toBe('applying');
    await vi.advanceTimersByTimeAsync(1000);
    expect(imports.step()).toBe('report');
  } finally {
    injector.destroy();
  }
});

it('chooses a destination and skips works through the session of its kind', async () => {
  const pending = work(1, 'PENDING', 'NOT_IN_CATALOG');
  const choose = vi.fn(async () => session('REVIEW', [{ ...pending, state: 'MATCHED', manual: true }]));
  const skip = vi.fn(async () => session('REVIEW', [{ ...pending, state: 'SKIPPED' }]));
  const { injector, imports } = harness({ current: vi.fn(async () => session('REVIEW', [pending])), choose, skip });

  try {
    await imports.load('server');
    await imports.choose(pending, { sourceId: 'src', mangaId: 'm' });
    expect(choose).toHaveBeenCalledWith('server', 'session-1', 1, { sourceId: 'src', mangaId: 'm' });
    expect(imports.session()?.works[0]?.manual).toBe(true);
    await imports.skip(pending, true);
    expect(skip).toHaveBeenCalledWith('server', 'session-1', 1, true);
    expect(imports.pending()).toEqual([]);
  } finally {
    injector.destroy();
  }
});

it('shows a typed refusal as a translation key and keeps the session', async () => {
  const refused = new HttpErrorResponse({ status: 409, error: { code: 'MIHON_UNRESOLVED_WORKS' } });
  const { injector, imports } = harness({
    current: vi.fn(async () => session('REVIEW', [work(1, 'PENDING', 'NOT_RECOGNIZED')])),
    confirm: vi.fn(async () => Promise.reject(refused)),
  });

  try {
    await imports.load('personal');
    await imports.confirm();
    expect(imports.error()).toBe('mihon.errors.MIHON_UNRESOLVED_WORKS');
    expect(imports.step()).toBe('review');
  } finally {
    injector.destroy();
  }
});

it('stops following the session when the screen goes away', async () => {
  const read = vi.fn(async () => session('APPLYING'));
  const { injector, imports } = harness({ current: vi.fn(async () => session('APPLYING')), session: read });

  await imports.load('personal');
  injector.destroy();
  await vi.advanceTimersByTimeAsync(5000);
  expect(read).not.toHaveBeenCalled();
});
