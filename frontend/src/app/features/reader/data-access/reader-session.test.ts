import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector } from '@angular/core';
import { describe, expect, it, vi } from 'vitest';
import { ReaderApi } from '../../../core/api/reader-api.js';
import { ReaderPreferencesApi } from '../../../core/api/reader-preferences-api.js';
import type { ChapterIdentity, EffectiveReaderPreferences, ReaderChapter, ReaderOptions } from '../../../core/api/reader.models.js';
import { NAVIGATION_PROTOCOL } from './online-concurrency.js';
import { ReaderSession } from './reader-session.js';

const identity = (chapterId: string): ChapterIdentity => ({ sourceId: 'toon', mangaId: '42', chapterId });

const chapter = (
  chapterId: string,
  origin: 'online' | 'downloaded' = 'online',
  readingId = `r-${chapterId}`,
  { count = 5, onlineConcurrency = origin === 'online' ? 4 : null }: { count?: number; onlineConcurrency?: number | null } = {},
): ReaderChapter => ({
  origin,
  readingId,
  chapter: { ...identity(chapterId), name: `Chapter ${chapterId}`, number: null, origin: null, unavailableReason: null },
  work: { title: 'Work', libraryId: null },
  images: Array.from({ length: count }, (_, index) => ({
    index,
    sourcePage: index,
    part: 1,
    width: null,
    height: null,
    contentType: null,
  })),
  previous: null,
  next: null,
  onlineConcurrency,
});

/** Image transfers that stay open until the test answers or the session aborts them. */
function transfers() {
  const open = new Map<number, { resolve: (blob: Blob) => void; signal?: AbortSignal }>();
  const image = vi.fn(
    (_readingId: string, index: number, signal?: AbortSignal) =>
      new Promise<Blob>((resolve, reject) => {
        open.set(index, { resolve, signal });
        signal?.addEventListener('abort', () => reject(new Error('aborted')));
      }),
  );
  const active = () => [...open].filter(([, transfer]) => !transfer.signal?.aborted).map(([index]) => index);

  return { image, open, active };
}

const failure = (status: number, body: unknown, blob = false) =>
  new HttpErrorResponse({ status, error: blob ? new Blob([JSON.stringify(body)]) : body });

const effective: EffectiveReaderPreferences = {
  mode: 'automatic',
  direction: 'rtl',
  doublePage: false,
  doublePageStart: 1,
  fit: 'screen',
  customized: false,
};

function harness(
  api: Partial<Record<keyof ReaderApi, unknown>>,
  preferences: Partial<Record<keyof ReaderPreferencesApi, unknown>> = {},
  protocol = '',
) {
  const injector = Injector.create({
    providers: [
      ReaderSession,
      { provide: NAVIGATION_PROTOCOL, useValue: () => protocol },
      {
        provide: ReaderApi,
        useValue: {
          imageUrl: (id: string, index: number) => `api/reader/readings/${id}/images/${index}`,
          abandonImage: vi.fn(async () => undefined),
          abandonVisit: vi.fn(async () => undefined),
          close: vi.fn(async () => undefined),
          closeOnUnload: vi.fn(),
          ...api,
        },
      },
      { provide: ReaderPreferencesApi, useValue: { effective: vi.fn(async () => effective), ...preferences } },
    ],
  });

  return { session: injector.get(ReaderSession), injector };
}

const settle = () => new Promise((resolve) => setTimeout(resolve, 0));

describe('reader session', () => {
  it('opens a downloaded webtoon in vertical mode even when its tall page was split', async () => {
    const downloaded = chapter('d', 'downloaded');
    // The cover and page 2 were split in two parts; each part alone looks like a manga page.
    const parts = [
      { sourcePage: 0, part: 1, width: 800, height: 1200 },
      { sourcePage: 0, part: 2, width: 800, height: 800 },
      { sourcePage: 1, part: 1, width: 800, height: 1200 },
      { sourcePage: 1, part: 2, width: 800, height: 800 },
      { sourcePage: 2, part: 1, width: 800, height: 1600 },
    ];

    downloaded.images = downloaded.images.map((image, index) => ({ ...image, ...parts[index]! }));
    const { session, injector } = harness({ chapter: vi.fn(async () => downloaded) });

    try {
      await session.open(identity('d'));
      expect(session.mode()).toBe('vertical');
      expect(session.options().mode).toBe('automatic');
    } finally {
      injector.destroy();
    }
  });

  it('detects a webtoon using normally loaded online images and remembers it for the current work', async () => {
    const { session, injector } = harness({ chapter: vi.fn(async (value: ChapterIdentity) => chapter(value.chapterId)) });

    try {
      // The cover never counts; the page after it is enough as soon as it is measured.
      await session.open(identity('1'));
      session.measure(0, 512, 1164);
      expect(session.mode()).toBe('paged');
      session.measure(1, 1080, 2451);
      expect(session.mode()).toBe('vertical');

      // Short pages 3 and 4 measured later lower the median, but the chapter stays a strip.
      session.measure(2, 1080, 1000);
      session.measure(3, 1080, 1000);
      expect(session.mode()).toBe('vertical');

      await session.open(identity('2'));
      expect(session.mode()).toBe('vertical');

      await session.open({ ...identity('3'), mangaId: 'another-work' });
      expect(session.mode()).toBe('paged');
    } finally {
      injector.destroy();
    }
  });

  it('waits for manual preferences and applies mode changes without saving a guessed mode', async () => {
    const delayed = Promise.withResolvers<EffectiveReaderPreferences>();
    const customize = vi.fn(async (_sourceId: string, _mangaId: string, options: ReaderOptions) => ({ ...options, customized: true }));
    const { session, injector } = harness({ chapter: vi.fn(async () => chapter('1')) }, { effective: () => delayed.promise, customize });

    try {
      const opened = session.open(identity('1'));

      await settle();
      expect(session.status()).toBe('loading');
      delayed.resolve({ ...effective, mode: 'paged', customized: true });
      await opened;

      session.measure(1, 800, 2500);
      expect(session.mode()).toBe('paged');
      expect(customize).not.toHaveBeenCalled();

      await session.customize({ mode: 'automatic' });
      expect(session.mode()).toBe('vertical');
      expect(customize).toHaveBeenLastCalledWith('toon', '42', expect.objectContaining({ mode: 'automatic' }));

      await session.customize({ mode: 'paged' });
      expect(session.mode()).toBe('paged');
    } finally {
      injector.destroy();
    }
  });

  it('ignores the late page list of a previous chapter', async () => {
    const replies = new Map<string, (value: ReaderChapter) => void>();
    const { session, injector } = harness({
      chapter: vi.fn((value: ChapterIdentity) => new Promise<ReaderChapter>((resolve) => replies.set(value.chapterId, resolve))),
    });

    try {
      void session.open(identity('1'));
      void session.open(identity('2'));
      replies.get('2')!(chapter('2'));
      await settle();
      replies.get('1')!(chapter('1'));
      await settle();
      expect(session.chapter()?.chapter.chapterId).toBe('2');
      expect(session.status()).toBe('ready');
    } finally {
      injector.destroy();
    }
  });

  it('serves downloaded images by address and fetches only the wanted online images, up to the server limit', async () => {
    const pending: ((blob: Blob) => void)[] = [];
    const image = vi.fn(() => new Promise<Blob>((resolve) => pending.push(resolve)));
    const chapters = [chapter('d', 'downloaded', 'r-d', { count: 12 }), chapter('o', 'online', 'r-o', { onlineConcurrency: 2 })];
    const { session, injector } = harness({ chapter: vi.fn(async () => chapters.shift()), image });

    try {
      await session.open(identity('d'));
      // Downloaded chapters have no application limit.
      session.want([0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11]);
      expect(session.sources().get(1)).toBe('api/reader/readings/r-d/images/1');
      expect(session.sources().size).toBe(12);
      expect(image).not.toHaveBeenCalled();

      await session.open(identity('o'));
      session.want([2, 3, 4]);
      expect(image).toHaveBeenCalledTimes(2);
      pending.shift()!(new Blob([new Uint8Array([1])]));
      await settle();
      expect(session.sources().get(2)).toMatch(/^blob:/);
      expect(image).toHaveBeenCalledTimes(3);
    } finally {
      injector.destroy();
    }
  });

  it('cancels the entire previous visit when the chapter changes', async () => {
    const image = vi.fn((_readingId: string, _index: number, signal?: AbortSignal) => {
      return new Promise<Blob>((_resolve, reject) => signal?.addEventListener('abort', () => reject(new Error('aborted'))));
    });
    const abandonVisit = vi.fn(async () => undefined);
    const chapters = [chapter('1'), chapter('2')];
    const open = vi.fn<ReaderApi['chapter']>(async () => chapters.shift()!);
    const { session, injector } = harness({ chapter: open, image, abandonVisit });

    try {
      await session.open(identity('1'));
      session.want([0, 1]);
      expect(image).toHaveBeenCalledTimes(2);
      await session.open(identity('2'));
      expect(abandonVisit).toHaveBeenCalledExactlyOnceWith(open.mock.calls[0]![2]);
      expect(open.mock.calls[1]![2]).not.toBe(open.mock.calls[0]![2]);
      expect(image.mock.calls.every(([, , signal]) => signal?.aborted)).toBe(true);
    } finally {
      injector.destroy();
    }
  });

  it('reports the visit on page unload before the page list has answered', async () => {
    const closeOnUnload = vi.fn();
    const open = vi.fn<ReaderApi['chapter']>(
      (_identity, signal) => new Promise((_, reject) => signal?.addEventListener('abort', () => reject(new Error('aborted')))),
    );
    const { session, injector } = harness({ chapter: open, closeOnUnload });

    try {
      const opening = session.open(identity('1'));
      const [, signal, visitId] = open.mock.calls[0]!;

      session.closeOnUnload(undefined);
      await opening;
      expect(signal?.aborted).toBe(true);
      expect(visitId).toMatch(/^[a-f0-9]{32}$/);
      expect(closeOnUnload).toHaveBeenCalledExactlyOnceWith(undefined, visitId);
      expect(session.error()).toBe('');
    } finally {
      injector.destroy();
    }
  });

  it('uses the server limit over HTTP/2 and at most 4 over HTTP/1.1 or an unknown protocol', async () => {
    for (const [protocol, expected] of [
      ['h2', 8],
      ['h3', 8],
      ['http/1.1', 4],
      ['', 4],
    ] as const) {
      const { image, active } = transfers();
      const { session, injector } = harness(
        { chapter: vi.fn(async () => chapter('1', 'online', 'r-1', { count: 10, onlineConcurrency: 8 })), image },
        {},
        protocol,
      );

      try {
        await session.open(identity('1'));
        session.want([0, 1, 2, 3, 4, 5, 6, 7, 8, 9]);
        expect(active(), protocol).toEqual([0, 1, 2, 3, 4, 5, 6, 7].slice(0, expected));
      } finally {
        injector.destroy();
      }
    }
  });

  it('keeps a transfer that leaves the window and shows its image without another request', async () => {
    const { image, open, active } = transfers();
    const abandonImage = vi.fn(async () => undefined);
    const { session, injector } = harness({
      chapter: vi.fn(async () => chapter('1', 'online', 'r-1', { count: 10 })),
      image,
      abandonImage,
    });

    try {
      await session.open(identity('1'));
      session.want([0, 1]);
      session.want([5, 6]);
      expect(active()).toEqual([0, 1, 5, 6]);
      expect(abandonImage).not.toHaveBeenCalled();
      open.get(0)!.resolve(new Blob(['page 0']));
      await settle();
      session.want([0, 1]);
      expect(session.sources().has(0)).toBe(true);
      expect(image.mock.calls.filter(([, index]) => index === 0)).toHaveLength(1);
    } finally {
      injector.destroy();
    }
  });

  it('aborts the transfer farthest from the current page when the window needs a slot', async () => {
    const { image, active } = transfers();
    const abandonImage = vi.fn(async () => undefined);
    const { session, injector } = harness({
      chapter: vi.fn(async () => chapter('1', 'online', 'r-1', { count: 20 })),
      image,
      abandonImage,
    });

    try {
      await session.open(identity('1'));
      session.want([0, 1, 2, 3]);
      // Page 10 is current: 0 is the farthest transfer outside the window, then 1.
      session.want([10, 11]);
      expect(abandonImage.mock.calls).toEqual([
        ['r-1', 0],
        ['r-1', 1],
      ]);
      expect(active()).toEqual([2, 3, 10, 11]);
    } finally {
      injector.destroy();
    }
  });

  it('obtains an expired reading again and continues without an error', async () => {
    const chapterCalls = vi.fn(async () => chapter('1', 'online', `r-${chapterCalls.mock.calls.length}`));
    let first = true;
    const image = vi.fn(async (readingId: string) => {
      if (first) {
        first = false;

        throw failure(410, { code: 'READING_EXPIRED' }, true);
      }

      return new Blob([readingId]);
    });
    const { session, injector } = harness({ chapter: chapterCalls, image });

    try {
      await session.open(identity('1'));
      session.want([0]);
      await settle();
      await settle();
      session.want([0]);
      await settle();
      expect(chapterCalls).toHaveBeenCalledTimes(2);
      expect(session.chapter()?.readingId).toBe('r-2');
      expect(session.sources().has(0)).toBe(true);
      expect(session.error()).toBe('');
      expect(session.status()).toBe('ready');
    } finally {
      injector.destroy();
    }
  });

  it('reports unavailable chapters with their reason and other failures as errors', async () => {
    const replies = [
      failure(404, { code: 'CHAPTER_UNAVAILABLE', reason: 'SOURCE_UNAVAILABLE' }),
      failure(502, { code: 'TIMEOUT' }),
      new HttpErrorResponse({ status: 0 }),
      failure(429, { code: 'SOURCE_LIMITED', pausedUntil: 1_800_000_000_000 }),
    ];
    const { session, injector } = harness({
      chapter: vi.fn(async () => {
        throw replies.shift();
      }),
    });

    try {
      await session.open(identity('1'));
      expect(session.status()).toBe('unavailable');
      expect(session.unavailableReason()).toBe('SOURCE_UNAVAILABLE');
      await session.open(identity('2'));
      expect(session.status()).toBe('error');
      expect(session.error()).toBe('errors.TIMEOUT');
      await session.open(identity('3'));
      expect(session.error()).toBe('errors.connection');
      expect(session.limitedUntil()).toBeNull();
      await session.open(identity('4'));
      expect([session.error(), session.limitedUntil()]).toEqual(['errors.SOURCE_LIMITED', 1_800_000_000_000]);
    } finally {
      injector.destroy();
    }
  });

  it('says until when the site makes its visitors wait for an image, and forgets it on another attempt', async () => {
    let limited = true;
    const image = vi.fn(async () => {
      if (limited) {
        throw failure(429, { code: 'SOURCE_LIMITED', pausedUntil: 1_800_000_000_000 }, true);
      }

      return new Blob(['image']);
    });
    const { session, injector } = harness({ chapter: vi.fn(async () => chapter('r')), image });

    try {
      await session.open(identity('1'));
      session.want([0]);
      await settle();
      await settle();
      expect([session.error(), session.limitedUntil()]).toEqual(['errors.SOURCE_LIMITED', 1_800_000_000_000]);
      limited = false;
      await session.retry();
      expect([session.error(), session.limitedUntil()]).toEqual(['', null]);
    } finally {
      injector.destroy();
    }
  });

  it('keeps an image interrupted by a verification pending until it continues', async () => {
    let verify = true;
    const image = vi.fn(async () => {
      if (verify) {
        throw failure(
          409,
          { code: 'VERIFICATION_REQUIRED', verification: { verificationId: 'v1', state: 'WAITING_FOR_HUMAN', expiresAt: 9 } },
          true,
        );
      }

      return new Blob(['ok']);
    });
    const { session, injector } = harness({ chapter: vi.fn(async () => chapter('1')), image });

    try {
      await session.open(identity('1'));
      session.want([0]);
      await settle();
      await settle();
      expect(session.status()).toBe('verification');
      expect(session.verification()?.verificationId).toBe('v1');
      session.want([0, 1]);
      expect(image).toHaveBeenCalledTimes(1);
      verify = false;
      await session.continueAfterVerification();
      await settle();
      expect(session.status()).toBe('ready');
      expect(session.sources().has(0)).toBe(true);
    } finally {
      injector.destroy();
    }
  });

  it('applies a customization at once and restores the confirmed options when saving fails', async () => {
    const customize = vi
      .fn()
      .mockResolvedValueOnce({ ...effective, direction: 'ltr', customized: true })
      .mockRejectedValueOnce(failure(400, { code: 'INVALID_DOUBLE_PAGE_START' }));
    const useDefault = vi.fn(async () => ({ ...effective, mode: 'vertical', customized: false }));
    const { session, injector } = harness({ chapter: vi.fn(async () => chapter('1')) }, { customize, useDefault });

    try {
      await session.open(identity('1'));
      await settle();
      const saving = session.customize({ direction: 'ltr' });

      expect(session.options().direction).toBe('ltr');
      await saving;
      expect(session.customized()).toBe(true);
      await session.customize({ doublePageStart: 0 });
      expect(session.options().doublePageStart).toBe(1);
      expect(session.options().direction).toBe('ltr');
      expect(session.preferencesError()).toBe('readerErrors.INVALID_DOUBLE_PAGE_START');
      await session.useDefault();
      expect(session.customized()).toBe(false);
      expect(session.options().mode).toBe('vertical');
      expect(customize).toHaveBeenCalledWith('toon', '42', expect.objectContaining({ direction: 'ltr' }));
    } finally {
      injector.destroy();
    }
  });
});
