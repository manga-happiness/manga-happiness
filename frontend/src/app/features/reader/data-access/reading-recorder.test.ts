import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector } from '@angular/core';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ReadingProgressApi } from '../../../core/api/reading-progress-api.js';
import type { ChapterIdentity } from '../../../core/api/reader.models.js';
import type { ChapterProgress, ReadingPosition } from '../../../core/api/reading-progress.models.js';
import { ReadingRecorder, SAVE_INTERVAL_MS } from './reading-recorder.js';

const chapter = (chapterId = 'c1'): ChapterIdentity => ({ sourceId: 'toon', mangaId: '42', chapterId });
const at = (sourcePage: number): ReadingPosition => ({ sourcePage, part: 1, imageIndex: sourcePage });
const progress = (revision: number, state: ChapterProgress['state'] = 'reading', page = 1): ChapterProgress => ({
  ...chapter(),
  state,
  position: state === 'reading' ? at(page) : null,
  revision,
  updatedAt: revision,
});
const conflict = (stored: ChapterProgress | null) =>
  new HttpErrorResponse({ status: 409, error: { code: 'PROGRESS_CONFLICT', progress: stored } });

function harness(api: Partial<Record<keyof ReadingProgressApi, unknown>>) {
  const injector = Injector.create({ providers: [ReadingRecorder, { provide: ReadingProgressApi, useValue: api }] });

  return { recorder: injector.get(ReadingRecorder), injector };
}

describe('reading recorder', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  it('starts tracking at the second source page and can then save a return to the first', async () => {
    const firstPage = at(0);
    const secondPart = { ...firstPage, part: 2, imageIndex: 1 };
    const secondPage = { ...at(1), imageIndex: 2 };
    const savePosition = vi.fn(async (_: ChapterIdentity, position: ReadingPosition, base: number) => ({
      progress: { ...progress(base + 1), position },
    }));
    const { recorder, injector } = harness({ savePosition });

    recorder.begin(1, chapter(), null);
    recorder.displayed(firstPage);
    await vi.advanceTimersByTimeAsync(SAVE_INTERVAL_MS);
    recorder.displayed(secondPart);
    await recorder.flush();
    recorder.end();
    expect(savePosition).not.toHaveBeenCalled();

    recorder.begin(2, chapter(), progress(4, 'unread'));
    recorder.displayed(firstPage);
    await recorder.flush();
    expect(savePosition).not.toHaveBeenCalled();

    recorder.displayed(secondPage);
    await recorder.flush();
    expect(savePosition).toHaveBeenLastCalledWith(chapter(), secondPage, 4);
    recorder.displayed(firstPage);
    await recorder.flush();
    expect(savePosition).toHaveBeenLastCalledWith(chapter(), firstPage, 5);
    injector.destroy();
  });

  it('throttles saves, sends the last displayed position and carries the revision forward', async () => {
    let revision = 0;
    const savePosition = vi.fn(async (_: ChapterIdentity, position: ReadingPosition, base: number) => {
      expect(base).toBe(revision);
      revision++;

      return { progress: { ...progress(revision), position } };
    });
    const { recorder, injector } = harness({ savePosition });

    recorder.begin(1, chapter(), null);
    recorder.displayed(at(1));
    recorder.displayed(at(2));
    await vi.advanceTimersByTimeAsync(0);
    expect(savePosition).toHaveBeenCalledTimes(1);
    expect(savePosition.mock.calls[0]![1]).toEqual(at(2));

    recorder.displayed(at(3));
    recorder.displayed(at(4));
    await vi.advanceTimersByTimeAsync(SAVE_INTERVAL_MS - 10);
    expect(savePosition).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(10);
    expect(savePosition).toHaveBeenCalledTimes(2);
    expect(savePosition.mock.calls[1]![1]).toEqual(at(4));
    injector.destroy();
  });

  it('does not save the position it opened at and sends the pending one when the visit ends', async () => {
    const savePosition = vi.fn(async () => ({ progress: progress(6, 'reading', 7) }));
    const { recorder, injector } = harness({ savePosition });

    recorder.begin(1, chapter(), progress(5, 'reading', 3));
    recorder.displayed(at(3));
    await vi.advanceTimersByTimeAsync(SAVE_INTERVAL_MS);
    expect(savePosition).not.toHaveBeenCalled();

    recorder.displayed(at(7));
    recorder.end();
    await vi.advanceTimersByTimeAsync(0);
    expect(savePosition).toHaveBeenCalledWith(chapter(), at(7), 5);
    injector.destroy();
  });

  it('adopts the stored progress on a conflict and drops that save', async () => {
    const savePosition = vi
      .fn()
      .mockRejectedValueOnce(conflict(progress(9, 'unread')))
      .mockResolvedValue({ progress: progress(10, 'reading', 4) });
    const { recorder, injector } = harness({ savePosition });

    recorder.begin(1, chapter(), progress(2));
    recorder.displayed(at(3));
    await vi.advanceTimersByTimeAsync(SAVE_INTERVAL_MS);
    expect(savePosition).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(SAVE_INTERVAL_MS * 3);
    expect(savePosition).toHaveBeenCalledTimes(1);

    // The next displayed position writes again, based on the adopted revision.
    recorder.displayed(at(4));
    await vi.advanceTimersByTimeAsync(SAVE_INTERVAL_MS);
    expect(savePosition).toHaveBeenLastCalledWith(chapter(), at(4), 9);
    injector.destroy();
  });

  it('never lets a late answer of a previous visit change the new one', async () => {
    let answer: (value: unknown) => void = () => undefined;
    const savePosition = vi
      .fn()
      .mockImplementationOnce(() => new Promise((resolve) => (answer = resolve)))
      .mockResolvedValue({ progress: progress(4, 'reading', 8) });
    const { recorder, injector } = harness({ savePosition });

    recorder.begin(1, chapter(), progress(1));
    recorder.displayed(at(5));
    await vi.advanceTimersByTimeAsync(0);
    recorder.begin(2, chapter(), progress(3));
    answer({ progress: progress(99) });
    await vi.advanceTimersByTimeAsync(0);
    recorder.displayed(at(8));
    await vi.advanceTimersByTimeAsync(SAVE_INTERVAL_MS);
    expect(savePosition).toHaveBeenLastCalledWith(chapter(), at(8), 3);
    injector.destroy();
  });

  it('completes once after the pending save and ignores positions of a read chapter', async () => {
    const order: string[] = [];
    const savePosition = vi.fn(async () => {
      order.push('position');

      return { progress: progress(2) };
    });
    const complete = vi.fn(async (_: ChapterIdentity, base: number) => {
      order.push(`complete:${base}`);

      return { progress: progress(3, 'read') };
    });
    const { recorder, injector } = harness({ savePosition, complete });

    recorder.begin(1, chapter(), progress(1));
    recorder.displayed(at(9));
    await vi.advanceTimersByTimeAsync(0);
    await recorder.complete();
    await recorder.complete();
    recorder.displayed(at(2));
    await vi.advanceTimersByTimeAsync(SAVE_INTERVAL_MS * 2);
    expect(order).toEqual(['position', 'complete:2']);
    injector.destroy();
  });

  it('keeps an unsent position for the next save when the server is unreachable', async () => {
    const savePosition = vi
      .fn()
      .mockRejectedValueOnce(new HttpErrorResponse({ status: 0 }))
      .mockResolvedValue({ progress: progress(2) });
    const { recorder, injector } = harness({ savePosition });

    recorder.begin(1, chapter(), progress(1));
    recorder.displayed(at(6));
    await vi.advanceTimersByTimeAsync(0);
    await vi.advanceTimersByTimeAsync(SAVE_INTERVAL_MS);
    expect(savePosition).toHaveBeenCalledTimes(2);
    expect(savePosition).toHaveBeenLastCalledWith(chapter(), at(6), 1);
    injector.destroy();
  });

  it('saves the pending position at once when the page is hidden', async () => {
    const savePosition = vi.fn(async (_: ChapterIdentity, position: ReadingPosition) => ({ progress: { ...progress(5), position } }));
    const { recorder, injector } = harness({ savePosition });

    recorder.begin(1, chapter(), progress(4, 'reading', 3));
    recorder.displayed(at(1));
    await vi.advanceTimersByTimeAsync(0);
    recorder.displayed(at(2));
    recorder.flushOnHide();
    await vi.advanceTimersByTimeAsync(0);
    // The second save did not wait for the interval.
    expect(savePosition).toHaveBeenCalledTimes(2);
    expect(savePosition).toHaveBeenLastCalledWith(chapter(), at(2), 5);
    recorder.flushOnHide();
    await vi.advanceTimersByTimeAsync(SAVE_INTERVAL_MS);
    expect(savePosition).toHaveBeenCalledTimes(2);
    injector.destroy();
  });
});
