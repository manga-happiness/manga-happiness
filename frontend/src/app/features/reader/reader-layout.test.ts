import { describe, expect, it } from 'vitest';
import { DEFAULT_READER_OPTIONS } from '../../core/api/reader.models.js';
import type { ReaderDisplayMode, ReaderOptions } from '../../core/api/reader.models.js';
import { displayOrder, layout, screenOf, sideMovesForward } from './reader-layout.js';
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
