import { describe, expect, it } from 'vitest';
import { DEFAULT_READER_OPTIONS } from '../../core/api/reader.models.js';
import type { ReaderDisplayMode, ReaderOptions } from '../../core/api/reader.models.js';
import { displayOrder, layout, looksLikeWebtoon, screenOf, sideMovesForward } from './reader-layout.js';
import type { LayoutImage } from './reader-layout.js';

const portrait = (count: number): LayoutImage[] => Array.from({ length: count }, () => ({ width: 800, height: 1200 }));
const paged = (overrides: Partial<ReaderOptions & { mode: ReaderDisplayMode }> = {}): ReaderOptions & { mode: ReaderDisplayMode } => ({
  ...DEFAULT_READER_OPTIONS,
  mode: 'paged',
  ...overrides,
});
const numbered = (screens: readonly (readonly number[])[]) => screens.map((screen) => screen.map((index) => index + 1));

describe('reader layout', () => {
  it('shows one image per screen without double page', () => {
    expect(numbered(layout(portrait(3), paged()).screens)).toEqual([[1], [2], [3]]);
  });

  it('keeps the cover alone when double page starts at image 2', () => {
    expect(numbered(layout(portrait(5), paged({ doublePage: true, doublePageStart: 2 })).screens)).toEqual([[1], [2, 3], [4, 5]]);
  });

  it('starts pairing at image 3 and puts the earlier image on the right in Japanese direction', () => {
    const { screens } = layout(portrait(6), paged({ doublePage: true, doublePageStart: 3, direction: 'rtl' }));

    expect(numbered(screens)).toEqual([[1], [2], [3, 4], [5, 6]]);
    expect(displayOrder(screens[2]!, 'rtl').map((index) => index + 1)).toEqual([4, 3]);
    expect(displayOrder(screens[2]!, 'ltr').map((index) => index + 1)).toEqual([3, 4]);
  });

  it('shows a wide image alone and restarts pairing after it', () => {
    const images = portrait(7);

    images[3] = { width: 1600, height: 1200 };
    expect(numbered(layout(images, paged({ doublePage: true, doublePageStart: 1 })).screens)).toEqual([[1, 2], [3], [4], [5, 6], [7]]);
  });

  it('shows the last image alone and every image alone when the start is beyond the last image', () => {
    expect(numbered(layout(portrait(3), paged({ doublePage: true, doublePageStart: 1 })).screens)).toEqual([[1, 2], [3]]);
    expect(numbered(layout(portrait(4), paged({ doublePage: true, doublePageStart: 9 })).screens)).toEqual([[1], [2], [3], [4]]);
  });

  it('lays out unknown sizes as portrait and keeps the anchor image when sizes become known', () => {
    const unknown: LayoutImage[] = Array.from({ length: 5 }, () => ({}));
    const options = paged({ doublePage: true, doublePageStart: 1 });
    const before = layout(unknown, options, 3);

    expect(numbered(before.screens)).toEqual([[1, 2], [3, 4], [5]]);
    expect(before.anchor).toBe(1);
    unknown[1] = { width: 2000, height: 1000 };
    const after = layout(unknown, options, 3);

    expect(numbered(after.screens)).toEqual([[1], [2], [3, 4], [5]]);
    expect(after.screens[after.anchor]).toContain(3);
  });

  it('ignores direction and double page in vertical mode', () => {
    const result = layout(portrait(4), paged({ mode: 'vertical', doublePage: true, direction: 'rtl' }), 2);

    expect(result.screens).toEqual([[0, 1, 2, 3]]);
    expect(result.anchor).toBe(0);
  });

  it('clamps positions outside the chapter and mirrors sides in Japanese direction', () => {
    const { screens } = layout(portrait(3), paged());

    expect(screenOf(screens, 10)).toBe(2);
    expect(screenOf(screens, -1)).toBe(0);
    expect(layout([], paged()).screens).toEqual([]);
    expect(sideMovesForward('right', 'ltr')).toBe(true);
    expect(sideMovesForward('left', 'ltr')).toBe(false);
    expect(sideMovesForward('left', 'rtl')).toBe(true);
    expect(sideMovesForward('right', 'rtl')).toBe(false);
  });
});

describe('webtoon detection', () => {
  const pages = (sizes: readonly (LayoutImage | null)[], sourcePages = sizes.map((_, index) => index)) => ({
    images: sourcePages.map((sourcePage, index) => ({ index, sourcePage })),
    sizes,
  });
  const detect = ({ images, sizes }: ReturnType<typeof pages>) => looksLikeWebtoon(images, sizes);
  const slice = { width: 1080, height: 2463 };
  const manga = { width: 1200, height: 1700 };

  it('reads slices twice as tall as they are wide as a strip, and manga pages as pages', () => {
    expect(detect(pages([slice, slice, slice]))).toBe(true);
    expect(detect(pages([manga, manga, manga]))).toBe(false);
    expect(
      detect(
        pages([
          { width: 800, height: 1600 },
          { width: 800, height: 1600 },
          { width: 800, height: 1600 },
        ]),
      ),
    ).toBe(true);
  });

  it('never lets one tall page decide a manga chapter', () => {
    expect(detect(pages([...Array.from({ length: 19 }, () => manga), { width: 800, height: 2400 }]))).toBe(false);
  });

  it('decides by the median, so a short last slice does not matter', () => {
    expect(detect(pages([slice, slice, { width: 1080, height: 400 }]))).toBe(true);
    expect(detect(pages([slice, { width: 1080, height: 1300 }, slice, { width: 1080, height: 1300 }]))).toBe(false);
    expect(detect(pages([slice, { width: 1080, height: 3000 }, slice, { width: 1080, height: 1300 }]))).toBe(true);
  });

  it('waits for three measured pages, or every page of a shorter chapter', () => {
    expect(detect(pages([slice, slice, null, null]))).toBe(false);
    expect(detect(pages([slice, null, slice, slice]))).toBe(true);
    expect(detect(pages([slice, slice]))).toBe(true);
    expect(detect(pages([slice]))).toBe(true);
    expect(detect(pages([]))).toBe(false);
  });

  it('adds the parts of a split page and ignores a page while one of its parts is unknown', () => {
    const half = { width: 800, height: 1000 };

    expect(detect(pages([half, half, half, half, half, half], [0, 0, 1, 1, 2, 2]))).toBe(true);
    expect(detect(pages([half, half, half, half, half, half]))).toBe(false);
    expect(detect(pages([half, null, half, half, half, half], [0, 0, 1, 1, 2, 2]))).toBe(false);
  });
});
